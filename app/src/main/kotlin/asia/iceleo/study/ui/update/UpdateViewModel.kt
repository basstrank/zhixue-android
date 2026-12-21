package asia.iceleo.study.ui.update

import android.app.Application
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import asia.iceleo.study.data.update.UpdateDownload
import asia.iceleo.study.data.update.UpdateOffer
import asia.iceleo.study.data.update.UpdatePackage
import asia.iceleo.study.data.update.UpdateResponse
import asia.iceleo.study.data.update.checkForUpdate
import asia.iceleo.study.data.update.parseUpdateResponse
import asia.iceleo.study.data.update.readRequiredPolicy
import asia.iceleo.study.data.update.storedRequiredPolicy
import asia.iceleo.study.data.update.toSavedJson
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal enum class UpdatePhase { IDLE, AVAILABLE, DOWNLOADING, VERIFYING, READY, FAILED }

internal data class UpdateUiState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val offer: UpdateOffer? = null,
    val visible: Boolean = false,
    val percent: Int? = null,
    val message: String? = null,
) {
    val hasDialog: Boolean get() = (visible && offer != null) || message != null
}

internal fun shouldShowRestoredDownload(
    manual: Boolean,
    status: UpdateDownload,
    snoozeUntil: Long,
    now: Long,
): Boolean = manual || status is UpdateDownload.Progress || !isUpdateSnoozed(snoozeUntil, now)

internal class UpdateViewModel private constructor(
    app: Application,
    private val updateFetch: suspend (Long, String) -> UpdateResponse,
    private val clock: () -> Long,
    private val packages: UpdatePackage,
) : AndroidViewModel(app) {
    constructor(app: Application) : this(
        app = app,
        updateFetch = { installedCode, installId -> checkForUpdate(installedCode, installId) },
        clock = { System.currentTimeMillis() },
        packages = UpdatePackage(app),
    )

    internal constructor(
        app: Application,
        updateFetch: suspend (Long, String) -> UpdateResponse,
        clock: () -> Long = { System.currentTimeMillis() },
    ) : this(
        app = app,
        updateFetch = updateFetch,
        clock = clock,
        packages = UpdatePackage(app),
    )

    internal constructor(
        app: Application,
        updateFetch: suspend (Long, String) -> UpdateResponse,
        clock: () -> Long,
        readDownloadStatus: suspend (Long) -> UpdateDownload,
    ) : this(app, updateFetch, clock, UpdatePackage(app)) {
        this.readDownloadStatus = readDownloadStatus
    }

    private val prefs = app.getSharedPreferences("app_update", 0)
    private val scheduleStore = UpdateSchedulePreferences(prefs)
    private val scheduler = UpdateCheckScheduler(
        store = scheduleStore,
        clock = clock,
        fetch = { code, installId ->
            event("check")
            updateFetch(code, installId)
        },
    )
    private val mutableState = MutableStateFlow(UpdateUiState())
    val state = mutableState.asStateFlow()
    private var work: Job? = null
    private var checkJob: Job? = null
    private var installedCode = 0L
    private var downloadId: Long? = null
    private var pendingManualFeedback = false
    private var readDownloadStatus: suspend (Long) -> UpdateDownload = { id -> downloadStatus(id) }

    fun check(manual: Boolean = false) {
        val current = state.value
        if (manual && current.phase in setOf(UpdatePhase.DOWNLOADING, UpdatePhase.VERIFYING, UpdatePhase.READY)) {
            mutableState.update { it.copy(visible = true) }
            return
        }
        if (current.phase == UpdatePhase.READY) return
        if (checkJob?.isActive == true) {
            if (manual) pendingManualFeedback = true
            return
        }
        if (work?.isActive == true) return
        pendingManualFeedback = false
        var manualFeedback = manual
        val job = viewModelScope.launch {
            try {
                // The update channel needs a trustworthy anchor: the configured fingerprint in
                // release builds, or the installed certificate while verifying a debug build.
                if (withContext(Dispatchers.IO) { packages.trustedInstalledSigners().isEmpty() }) {
                    manualFeedback = consumePendingManualFeedback(manualFeedback)
                    if (manualFeedback) {
                        mutableState.update { it.copy(message = packages.channelUnavailableMessage()) }
                    }
                    return@launch
                }
                val restored = withContext(Dispatchers.IO) { restore() }
                manualFeedback = consumePendingManualFeedback(manualFeedback)
                if (restored != null) {
                    // An update that is already downloading or waiting to install is shown again
                    // unless the user postponed an already-downloaded package. An in-progress
                    // download always wins over a stale snooze from an earlier offer.
                    val id = requireNotNull(downloadId)
                    val status = readDownloadStatus(id)
                    manualFeedback = consumePendingManualFeedback(manualFeedback)
                    val snoozeUntil = prefs.getLong("snoozeUntil", 0L)
                    if (shouldShowRestoredDownload(manualFeedback, status, snoozeUntil, clock())) {
                        if (status is UpdateDownload.Progress) scheduleStore.clearSnooze()
                        monitor(restored)
                    }
                    return@launch
                }
                // A required update must block again right after a restart. Restoring the still-valid
                // policy happens before the regular interval throttle, otherwise a recent check would
                // silently downgrade a forced update into "nothing to do".
                val forced = withContext(Dispatchers.IO) { restoreRequiredPolicy() }
                manualFeedback = consumePendingManualFeedback(manualFeedback)
                if (forced != null) {
                    mutableState.value = UpdateUiState(UpdatePhase.AVAILABLE, forced, visible = true)
                    return@launch
                }
                var result: UpdateCheckResult = UpdateCheckResult.Skipped
                while (true) {
                    manualFeedback = consumePendingManualFeedback(manualFeedback)
                    val attempt = withContext(Dispatchers.IO) { scheduler.check(manualFeedback, installedCode) }
                    if (attempt is UpdateCheckResult.Skipped) {
                        val lateManual = pendingManualFeedback
                        pendingManualFeedback = false
                        if (lateManual) {
                            manualFeedback = true
                            continue
                        }
                        return@launch
                    }
                    result = attempt
                    break
                }
                manualFeedback = consumePendingManualFeedback(manualFeedback)
                when (result) {
                    UpdateCheckResult.InFlight, UpdateCheckResult.Skipped -> return@launch
                    UpdateCheckResult.Failed -> {
                        if (manualFeedback) mutableState.update {
                            it.copy(message = "暂时无法检查更新，请稍后重试。")
                        }
                    }
                    is UpdateCheckResult.Success -> {
                        val response = result.response
                        val offer = response.offer
                        withContext(Dispatchers.IO) { rememberPolicy(offer, response.intervalHours) }
                        manualFeedback = consumePendingManualFeedback(manualFeedback)
                        if (offer != null) {
                            event("available", offer)
                            mutableState.value = UpdateUiState(UpdatePhase.AVAILABLE, offer, visible = true)
                        } else {
                            mutableState.value = UpdateUiState(
                                message = if (manualFeedback) "当前已是最新版本。" else null,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                manualFeedback = consumePendingManualFeedback(manualFeedback)
                if (manualFeedback) mutableState.update {
                    it.copy(message = "暂时无法检查更新，请稍后重试。")
                }
            } finally {
                pendingManualFeedback = false
                checkJob = null
            }
        }
        checkJob = job
        work = job
    }

    private fun consumePendingManualFeedback(current: Boolean): Boolean {
        val feedback = current || pendingManualFeedback
        pendingManualFeedback = false
        return feedback
    }

    private suspend fun downloadStatus(id: Long): UpdateDownload = try {
        withContext(Dispatchers.IO) { packages.status(id) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        UpdateDownload.Failed("无法读取下载状态，请重试。")
    }

    fun startDownload() {
        val offer = state.value.offer ?: return
        if (work?.isActive == true || state.value.phase != UpdatePhase.AVAILABLE) return
        mutableState.value = UpdateUiState(UpdatePhase.DOWNLOADING, offer, visible = true)
        work = viewModelScope.launch {
            try {
                downloadId = withContext(Dispatchers.IO) {
                    val id = packages.enqueue(offer)
                    val saved = JSONObject().put("id", id).put("offer", offer.toSavedJson())
                    if (!prefs.edit().putString("download", saved.toString()).remove("snoozeUntil").commit()) {
                        packages.remove(id, offer)
                        throw IOException("Cannot record update download")
                    }
                    event("download_start", offer)
                    id
                }
                monitor(offer)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(offer, "无法开始下载，请检查可用空间和网络。")
            }
        }
    }

    fun dismiss() {
        val current = state.value
        if (current.offer?.required == true) return
        if (current.phase in setOf(UpdatePhase.AVAILABLE, UpdatePhase.FAILED, UpdatePhase.READY)) {
            prefs.edit().putLong("snoozeUntil", clock() + DAY_MS).apply()
        }
        mutableState.update { it.copy(visible = false, message = null) }
    }

    fun clearMessage() = mutableState.update { it.copy(message = null) }

    fun installIntent(): Intent? {
        val current = state.value
        val offer = current.offer ?: return null
        if (current.phase != UpdatePhase.READY) return null
        return packages.installIntent(offer).also {
            if (it.action != Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) event("install_click", offer)
        }
    }

    /**
     * Remembers a required offer together with the window the server's policy is valid for. Keeping
     * it lets a restart block again before any network request, and a withdrawn or expired policy is
     * dropped so a failed or stale check can never lock the app.
     */
    private fun rememberPolicy(offer: UpdateOffer?, intervalHours: Int) {
        // Commit rather than apply: the policy must be durable before the offer becomes visible,
        // otherwise a process restart (or a test cleanup) can observe a half-written policy.
        val stored = offer?.let { storedRequiredPolicy(it, intervalHours, clock()) }
        val edit = prefs.edit()
        if (stored == null) edit.remove(KEY_POLICY).commit() else edit.putString(KEY_POLICY, stored).commit()
    }

    private fun restoreRequiredPolicy(): UpdateOffer? {
        val raw = prefs.getString(KEY_POLICY, null)
        val offer = readRequiredPolicy(raw, installedCode, clock())
        if (offer == null && raw != null) prefs.edit().remove(KEY_POLICY).commit()
        return offer
    }

    private fun restore(): UpdateOffer? {
        @Suppress("DEPRECATION")
        val installed = getApplication<Application>().let { it.packageManager.getPackageInfo(it.packageName, 0) }
        @Suppress("DEPRECATION")
        installedCode = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        val previous = prefs.getLong("installedCode", installedCode)
        if (installedCode > previous) event("install_ok", from = previous, to = installedCode)
        if (!prefs.contains("installedCode") || previous != installedCode) {
            scheduler.resetForVersionChange()
            prefs.edit().putLong("installedCode", installedCode).apply()
        }
        val saved = prefs.getString("download", null) ?: return null
        val record = runCatching { JSONObject(saved) }.getOrNull()
        val id = record?.optLong("id")?.takeIf { it > 0 }
        val savedOffer = record?.optJSONObject("offer")
        val offer = savedOffer?.let { runCatching { parseUpdateResponse(it, installedCode).offer }.getOrNull() }
        if (id != null && offer != null) {
            downloadId = id
            packages.cleanStaging(offer)
            return offer
        }
        if (id != null) runCatching { packages.remove(id) }
        packages.cleanStaging(null)
        prefs.edit().remove("download").apply()
        return null
    }

    private suspend fun monitor(offer: UpdateOffer) {
        val id = requireNotNull(downloadId)
        mutableState.value = UpdateUiState(UpdatePhase.DOWNLOADING, offer, visible = true)
        while (true) {
            val progress = try {
                withContext(Dispatchers.IO) { packages.status(id) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                UpdateDownload.Failed("无法读取下载状态，请重试。")
            }
            when (progress) {
                is UpdateDownload.Progress -> {
                    mutableState.update {
                        it.copy(percent = progress.percent, message = if (progress.paused) "下载已暂停，等待网络恢复。" else null)
                    }
                    delay(750)
                }
                UpdateDownload.Complete -> {
                    mutableState.update { it.copy(phase = UpdatePhase.VERIFYING, message = null) }
                    try {
                        withContext(Dispatchers.IO) { packages.stageAndVerify(id, offer, installedCode) }
                        event("download_ok", offer)
                        mutableState.value = UpdateUiState(UpdatePhase.READY, offer, visible = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        event("verify_fail", offer)
                        fail(offer, "安装包校验失败，请重新下载。")
                    }
                    return
                }
                is UpdateDownload.Failed -> {
                    fail(offer, progress.message)
                    return
                }
            }
        }
    }

    private suspend fun fail(offer: UpdateOffer, message: String) {
        withContext(Dispatchers.IO) {
            downloadId?.let { runCatching { packages.remove(it, offer) } }
            prefs.edit().remove("download").apply()
        }
        downloadId = null
        mutableState.value = UpdateUiState(UpdatePhase.FAILED, offer, visible = true, message = message)
    }

    @Synchronized
    private fun event(name: String, offer: UpdateOffer? = null, from: Long = installedCode, to: Long? = offer?.code) {
        val previous = runCatching { JSONArray(prefs.getString("events", "[]")) }.getOrElse { JSONArray() }
        val next = JSONArray()
        for (index in (previous.length() - 49).coerceAtLeast(0) until previous.length()) next.put(previous.opt(index))
        next.put(JSONObject().put("event", name).put("fromCode", from)
            .put("toCode", to ?: JSONObject.NULL).put("ts", clock()))
        prefs.edit().putString("events", next.toString()).apply()
    }
}

private const val HOUR_MS = 60L * 60 * 1000
private const val DAY_MS = 24 * HOUR_MS
private const val KEY_POLICY = "requiredPolicy"
