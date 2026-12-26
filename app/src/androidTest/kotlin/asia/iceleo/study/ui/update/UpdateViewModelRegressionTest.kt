package asia.iceleo.study.ui.update

import android.app.Application
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.update.UpdateDownload
import asia.iceleo.study.data.update.UpdateOffer
import asia.iceleo.study.data.update.UpdateResponse
import asia.iceleo.study.data.update.storedRequiredPolicy
import asia.iceleo.study.data.update.toSavedJson
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class UpdateViewModelRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as Application
    private val prefs = app.getSharedPreferences("app_update", 0)

    @Suppress("DEPRECATION")
    private val installed = PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0))
    private val now = 1_800_000_000_000L
    private val forced = UpdateOffer(
        installed + 2, "fixture", 1, "ab".repeat(32),
        "https://study.iceleo.asia/download/android/fixture.apk", "", true,
    )

    private fun withUpdateState(block: suspend () -> Unit) {
        val before = prefs.all.toMap()
        try {
            prefs.edit().clear().putLong("installedCode", installed).commit()
            runBlocking { withTimeout(5_000) { block() } }
        } finally {
            instrumentation.waitForIdleSync()
            restorePrefs(before)
        }
    }

    private fun saveDownload(offer: UpdateOffer) {
        val record = JSONObject().put("id", 4_000_000_001L).put("offer", offer.toSavedJson())
        prefs.edit().putString("download", record.toString()).commit()
    }

    private suspend fun UpdateViewModel.afterCheck(action: UpdateViewModel.() -> Unit): UpdateUiState {
        instrumentation.runOnMainSync { action() }
        return state.first { !it.restoring && !it.checking }
    }

    @Test
    fun inboxRestoresAnOptionalUpdateOfflineWithoutCreatingADownloadOrBlocking() = withUpdateState {
        val optional = forced.copy(required = false, changelog = "优化消息")
        val first = UpdateViewModel(app, { _, _ -> UpdateResponse(optional, 24) }, { now })
        assertTrue(first.afterCheck { onSignedIn("first") }.visible)
        instrumentation.runOnMainSync { first.dismiss() }
        val offline = UpdateViewModel(app, { _, _ -> throw IOException("offline") }, { now + 1 })
        val state = offline.afterCheck { onSignedIn("first") }
        assertFalse(state.hasDialog)
        assertFalse(state.blocksApp)
        assertNull(state.offer)
        assertEquals(optional.code, offline.reminder.value?.code)
        assertEquals("优化消息", offline.reminder.value?.summary)
        assertFalse(prefs.contains("download"))
        assertFalse(prefs.contains("requiredPolicy"))
        val later = UpdateViewModel(app, { _, _ -> UpdateResponse(null, 24) }, { now + 2 })
        later.afterCheck { check(manual = true) }
        assertNull(later.reminder.value)
        assertNull(UpdateSchedulePreferences(prefs).reminderFor(installed))
    }

    @Test
    fun previousSnoozeWithoutCachedMetadataCanBeConfirmedOfflineThenReplaced() = withUpdateState {
        val code = installed + 1
        prefs.edit().putLong("snoozeUntil", now + 60_000L).putLong("lastSuccessAt", now)
            .putString("events", """[{"event":"available","fromCode":$installed,"toCode":$code}]""").commit()
        var online = false
        val model = UpdateViewModel(app, { _, _ ->
            if (!online) throw IOException("offline")
            UpdateResponse(forced.copy(required = false), 24)
        }, { now })
        assertFalse(model.afterCheck { onSignedIn("restored") }.hasDialog)
        assertEquals(code, model.reminder.value?.code)
        assertTrue(model.reminder.value?.name.isNullOrBlank())
        online = true
        assertTrue(model.afterCheck { check(manual = true) }.visible)
        assertEquals(forced.code, model.reminder.value?.code)
        assertEquals(forced.name, model.reminder.value?.name)
    }

    @Test
    fun installedAndMandatoryUpdatesDoNotLeaveAnOptionalReminder() = withUpdateState {
        val store = UpdateSchedulePreferences(prefs)
        val state = UpdateScheduleState(lastSuccessAt = now)
        val optional = UpdateResponse(forced.copy(required = false), 24)
        store.saveSuccess(state, optional)
        assertNull(store.reminderFor(forced.code))
        assertNull(store.reminderFor(installed))
        store.saveSuccess(state, optional)
        store.saveSuccess(state, UpdateResponse(forced, 24))
        assertNull(store.reminderFor(installed))
    }

    @Test
    fun laterOnlyMutesTheCurrentLoginAndDoesNotRepeatOnResumeOrRotation() = withUpdateState {
        val optional = forced.copy(required = false)
        val requests = AtomicInteger()
        val model = UpdateViewModel(app, { _, _ ->
            requests.incrementAndGet()
            UpdateResponse(optional, 24)
        }, { now })
        assertTrue(model.afterCheck { onSignedIn("first") }.visible)
        instrumentation.runOnMainSync { model.dismiss() }
        assertFalse(model.afterCheck { check() }.visible)
        assertFalse(model.afterCheck { onSignedIn("first") }.visible)
        assertEquals(1, requests.get())
        val next = model.afterCheck { onSignedIn("second") }
        assertTrue(next.visible)
        assertEquals(optional, next.offer)
        assertFalse(next.blocksApp)
        assertEquals(2, requests.get())
        assertFalse(prefs.contains("snoozeUntil"))
        instrumentation.runOnMainSync { model.dismiss() }
        assertFalse(model.afterCheck { onSignedIn("second") }.visible)
        assertEquals(2, requests.get())
    }

    @Test
    fun restoredSignInRechecksLaterEvenDuringTheStartupCheck() = withUpdateState {
        val first = UpdateViewModel(app, { _, _ -> UpdateResponse(forced.copy(required = false), 24) }, { now })
        assertTrue(first.afterCheck { onSignedIn("restored") }.visible)
        instrumentation.runOnMainSync { first.dismiss() }
        val requests = AtomicInteger()
        val replacement = forced.copy(code = installed + 3, required = false)
        val restored = UpdateViewModel(app, { _, _ ->
            requests.incrementAndGet()
            UpdateResponse(replacement, 24)
        }, { now + 1_000 })
        val next = restored.afterCheck {
            check()
            onSignedIn("restored")
        }
        assertTrue(next.visible)
        assertEquals(replacement, next.offer)
        assertEquals(1, requests.get())
    }

    @Test
    fun loginDoesNotAnnounceAWithdrawnUpdateOrRepeatItsCheck() = withUpdateState {
        prefs.edit().putLong("snoozeUntil", now + 60_000).putLong("lastSuccessAt", now).commit()
        val requests = AtomicInteger()
        val model = UpdateViewModel(app, { _, _ ->
            requests.incrementAndGet()
            UpdateResponse(null, 24)
        }, { now })
        assertFalse(model.afterCheck { onSignedIn("next") }.hasDialog)
        assertFalse(prefs.contains("snoozeUntil"))
        assertFalse(model.afterCheck { onSignedIn("another") }.hasDialog)
        assertEquals(1, requests.get())
    }

    @Test
    fun aFailedLoginCheckStaysQuietAndResumesNormalRetries() = withUpdateState {
        prefs.edit().putLong("snoozeUntil", now + 86_400_000).putLong("lastSuccessAt", now).commit()
        var time = now
        val optional = forced.copy(required = false)
        val model = UpdateViewModel(app, { _, _ ->
            if (time == now) throw IOException("offline")
            UpdateResponse(optional, 24)
        }, { time })
        assertFalse(model.afterCheck { onSignedIn("next") }.hasDialog)
        assertEquals(1, prefs.getInt("checkFailures", 0))
        time += UPDATE_FIRST_RETRY_DELAY_MS
        assertTrue(model.afterCheck { check() }.visible)
    }

    @Test
    fun loginDuringDownloadRestoreChecksPolicyBeforeShowingTheSavedPackage() = withUpdateState {
        saveDownload(forced.copy(required = false))
        prefs.edit().putLong("snoozeUntil", now + 60_000).putLong("lastSuccessAt", now).commit()
        val reading = CompletableDeferred<Unit>()
        val status = CompletableDeferred<UpdateDownload>()
        val requests = AtomicInteger()
        val model = UpdateViewModel(app, { _, _ ->
            requests.incrementAndGet()
            UpdateResponse(null, 24)
        }, { now }, readDownloadStatus = {
            reading.complete(Unit)
            status.await()
        })
        instrumentation.runOnMainSync { model.check() }
        reading.await()
        instrumentation.runOnMainSync { model.onSignedIn("next") }
        status.complete(UpdateDownload.Complete)
        val result = model.state.first { !it.checking && !it.restoring }
        assertFalse(result.hasDialog)
        assertEquals(1, requests.get())
        assertFalse(prefs.contains("download"))
    }

    @Test
    fun aSnoozedOlderDownloadCannotHideTheActiveMinimumVersion() = withUpdateState {
        saveDownload(forced.copy(code = installed + 1, required = false))
        prefs.edit().putString("requiredPolicy", storedRequiredPolicy(forced, 24, now))
            .putLong("snoozeUntil", now + 60_000).putLong("lastSuccessAt", now).commit()
        val model = UpdateViewModel(app, { _, _ -> throw IOException() }, { now })
        instrumentation.runOnMainSync { model.check() }
        val state = model.state.first { it.visible }
        assertEquals(forced, state.offer)
        instrumentation.runOnMainSync { model.dismiss() }
        assertTrue(model.state.value.visible)
        assertFalse(prefs.contains("download"))
    }

    @Test
    fun aManualCheckCanWithdrawARequiredUpdateDuringItsLifetime() = withUpdateState {
        var reply = UpdateResponse(forced, 24)
        val model = UpdateViewModel(app, { _, _ -> reply }, { now })
        instrumentation.runOnMainSync { model.check() }
        model.state.first { it.offer == forced }
        reply = UpdateResponse(null, 24)
        instrumentation.runOnMainSync { model.check(manual = true) }
        val state = model.state.first { it.offer == null }
        assertFalse(state.visible)
        assertNull(prefs.getString("requiredPolicy", null))
    }

    @Test
    fun aFailedRefreshKeepsAValidBlockButReleasesItAtExpiry() = withUpdateState {
        var time = now
        val model = UpdateViewModel(app, { _, _ ->
            if (time == now) UpdateResponse(forced, 1) else throw IOException("offline")
        }, { time })
        instrumentation.runOnMainSync { model.check() }
        model.state.first { it.offer == forced }
        time += 10_000
        instrumentation.runOnMainSync { model.check(manual = true) }
        val offline = model.state.first { it.message != null }
        assertEquals(forced, offline.offer)
        assertTrue(offline.visible)
        time = now + 3_600_000
        instrumentation.runOnMainSync { model.check() }
        model.state.first { it.offer == null }
        assertFalse(prefs.contains("requiredPolicy"))
    }

    @Test
    fun aStaleRequiredDownloadCannotRestoreAWithdrawnPolicy() = withUpdateState {
        saveDownload(forced)
        prefs.edit().putString("requiredPolicy", storedRequiredPolicy(forced, 1, now - 3_600_000)).commit()
        val model = UpdateViewModel(app, { _, _ -> UpdateResponse(null, 24) }, { now })
        instrumentation.runOnMainSync { model.check(manual = true) }
        val state = model.state.first { it.message != null }
        assertNull(state.offer)
        assertFalse(prefs.contains("download"))
    }

    @Test
    fun aDuePolicyCheckCanOverrideSnoozeWhenAnOptionalUpdateBecomesRequired() = withUpdateState {
        prefs.edit().putLong("lastSuccessAt", now - 3_600_000).putInt("intervalHours", 1)
            .putLong("snoozeUntil", now + 60_000).commit()
        val model = UpdateViewModel(app, { _, _ -> UpdateResponse(forced, 1) }, { now })
        instrumentation.runOnMainSync { model.check() }
        val state = model.state.first { it.visible }
        assertEquals(forced, state.offer)
        assertFalse(prefs.contains("snoozeUntil"))
    }

    @Test
    fun installingAnIntermediateVersionChecksItsOwnPolicyBeforeReusingAnOldForceFlag() = withUpdateState {
        prefs.edit().putLong("installedCode", installed - 1)
            .putString("requiredPolicy", storedRequiredPolicy(forced, 24, now)).commit()
        val optional = forced.copy(required = false)
        val model = UpdateViewModel(app, { _, _ -> UpdateResponse(optional, 24) }, { now })
        instrumentation.runOnMainSync { model.check() }
        val result = model.state.first { !it.checking && !it.restoring }
        assertEquals(optional, result.offer)
        assertFalse(result.blocksApp)
    }

    @Test
    fun theSameDownloadSurvivesAChangeToOptionalAcrossARestart() = withUpdateState {
        saveDownload(forced)
        prefs.edit().putString("requiredPolicy", storedRequiredPolicy(forced, 24, now)).commit()
        val optional = forced.copy(required = false)
        fun newModel() = UpdateViewModel(app, { _, _ -> UpdateResponse(optional, 24) }, { now },
            readDownloadStatus = { UpdateDownload.Progress(35, paused = true) })
        val first = newModel()
        val second = newModel()
        try {
            instrumentation.runOnMainSync { first.check(manual = true) }
            val refreshed = first.state.first { it.percent == 35 }
            assertFalse(refreshed.blocksApp)
            instrumentation.runOnMainSync {
                first.viewModelScope.cancel()
                second.check()
            }
            val restored = second.state.first { !it.checking && !it.restoring }
            assertEquals(optional, restored.offer)
            assertEquals(UpdatePhase.DOWNLOADING, restored.phase)
        } finally {
            instrumentation.runOnMainSync {
                first.viewModelScope.cancel()
                second.viewModelScope.cancel()
            }
        }
    }

    @Test
    fun aFailedRequiredDownloadCanRefreshToAReplacementBuild() = withUpdateState {
        saveDownload(forced)
        prefs.edit().putString("requiredPolicy", storedRequiredPolicy(forced, 24, now))
            .putLong("lastSuccessAt", now).commit()
        val replacement = forced.copy(code = installed + 3, sha256 = "cd".repeat(32))
        val model = UpdateViewModel(app, { _, _ -> UpdateResponse(replacement, 24) }, { now })
        instrumentation.runOnMainSync { model.check() }
        model.state.first { it.phase == UpdatePhase.FAILED }
        instrumentation.runOnMainSync { model.check(manual = true) }
        assertTrue(model.state.first { it.offer == replacement }.visible)
    }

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

    private fun restorePrefs(before: Map<String, *>) = restoreUpdatePrefs(prefs, before)
}

internal fun restoreUpdatePrefs(prefs: android.content.SharedPreferences, before: Map<String, *>) {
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
