package asia.iceleo.study.ui.update

import android.app.Application
import androidx.core.content.pm.PackageInfoCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.update.UpdateDownload
import asia.iceleo.study.data.update.UpdateOffer
import asia.iceleo.study.data.update.UpdateResponse
import asia.iceleo.study.data.update.toSavedJson
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class UpdateViewModelRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as Application
    private val prefs = app.getSharedPreferences("app_update", 0)

    @Test
    fun manualCheckDuringAnAutomaticCheckStillShowsNoUpdateFeedback() {
        val before = prefs.all.toMap()
        try {
            prefs.edit().clear().commit()
            runBlocking {
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<UpdateResponse>()
                val fetches = AtomicInteger(0)
                val model = UpdateViewModel(
                    app = app,
                    updateFetch = { _, _ ->
                        fetches.incrementAndGet()
                        started.complete(Unit)
                        release.await()
                    },
                )

                instrumentation.runOnMainSync { model.check(manual = false) }
                withTimeout(5_000) { started.await() }
                instrumentation.runOnMainSync { model.check(manual = true) }
                release.complete(UpdateResponse(null, 24))

                val state = withTimeout(5_000) { model.state.first { it.message == "当前已是最新版本。" } }
                assertEquals("当前已是最新版本。", state.message)
                assertEquals(1, fetches.get())
            }
        } finally {
            restorePrefs(before)
        }
    }

    @Test
    fun manualCheckDuringAFailingAutomaticCheckStillShowsFailureFeedback() {
        val before = prefs.all.toMap()
        try {
            prefs.edit().clear().commit()
            runBlocking {
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val fetches = AtomicInteger(0)
                val model = UpdateViewModel(
                    app = app,
                    updateFetch = { _, _ ->
                        fetches.incrementAndGet()
                        started.complete(Unit)
                        release.await()
                        throw IOException("offline")
                    },
                )

                instrumentation.runOnMainSync { model.check(manual = false) }
                withTimeout(5_000) { started.await() }
                instrumentation.runOnMainSync { model.check(manual = true) }
                release.complete(Unit)

                val state = withTimeout(5_000) {
                    model.state.first { it.message == "暂时无法检查更新，请稍后重试。" }
                }
                assertEquals("暂时无法检查更新，请稍后重试。", state.message)
                assertEquals(1, fetches.get())
            }
        } finally {
            restorePrefs(before)
        }
    }

    @Test
    fun manualCheckDuringSnoozedRestoredDownloadLookupIsNotLost() {
        val before = prefs.all.toMap()
        try {
            prefs.edit().clear().commit()
            @Suppress("DEPRECATION")
            val installed = PackageInfoCompat.getLongVersionCode(
                app.packageManager.getPackageInfo(app.packageName, 0),
            )
            val offer = UpdateOffer(
                code = installed + 1,
                name = "fixture",
                size = 1,
                sha256 = "ab".repeat(32),
                url = "https://study.iceleo.asia/download/android/fixture-${installed + 1}.apk",
                changelog = "",
                required = false,
            )
            val missingDownloadId = 4_000_000_001L
            val now = 1_800_000_000_000L
            prefs.edit()
                .putLong("installedCode", installed)
                .putString(
                    "download",
                    JSONObject()
                        .put("id", missingDownloadId)
                        .put("offer", offer.toSavedJson())
                        .toString(),
                )
                .putLong("snoozeUntil", now + 60 * 60_000L)
                .commit()
            runBlocking {
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<UpdateDownload>()
                val updateFetches = AtomicInteger(0)
                val model = UpdateViewModel(
                    app = app,
                    updateFetch = { _, _ ->
                        updateFetches.incrementAndGet()
                        throw IOException("unexpected network request")
                    },
                    clock = { now },
                    readDownloadStatus = { _ ->
                        started.complete(Unit)
                        release.await()
                    },
                )

                instrumentation.runOnMainSync { model.check(manual = false) }
                withTimeout(5_000) { started.await() }
                instrumentation.runOnMainSync { model.check(manual = true) }
                release.complete(UpdateDownload.Complete)

                val state = withTimeout(5_000) {
                    model.state.first { it.phase == UpdatePhase.FAILED && it.visible }
                }
                assertEquals(offer.code, state.offer?.code)
                assertEquals(0, updateFetches.get())
            }
        } finally {
            restorePrefs(before)
        }
    }

    private fun restorePrefs(before: Map<String, *>) {
        val edit = prefs.edit().clear()
        before.forEach { (key, value) ->
            when (value) {
                is String -> edit.putString(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        edit.commit()
    }
}
