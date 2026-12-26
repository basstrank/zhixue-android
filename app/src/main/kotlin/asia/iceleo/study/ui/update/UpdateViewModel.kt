package asia.iceleo.study.ui.update

import android.app.Application
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import asia.iceleo.study.data.update.UpdateDownload
import asia.iceleo.study.data.update.UpdateOffer
import asia.iceleo.study.data.update.UpdatePackage
import asia.iceleo.study.data.update.UpdateResponse
import asia.iceleo.study.data.update.checkForUpdate
import asia.iceleo.study.data.update.parseUpdateResponse
import asia.iceleo.study.data.update.RequiredWindow
import asia.iceleo.study.data.update.readRequiredWindow
import asia.iceleo.study.data.update.toSavedJson
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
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
    val restoring: Boolean = false,
    val checking: Boolean = false,
    val requiredUntil: Long? = null,
) {
    val blocksApp: Boolean get() = restoring || offer?.required == true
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
    private val mutableState = MutableStateFlow(UpdateUiState(restoring = true))
    val state = mutableState.asStateFlow()
    private val mutableReminder = MutableStateFlow<UpdateReminder?>(null)
    val reminder = mutableReminder.asStateFlow()
    private var work: Job? = null
    private var checkJob: Job? = null
    private var installedCode = 0L
    private var downloadId: Long? = null
    private var pendingManualFeedback = false
    private var lastLoginSessionId: String? = null
    private var pendingLoginCheck = false
    private var readDownloadStatus: suspend (Long) -> UpdateDownload = { id -> downloadStatus(id) }

    fun onSignedIn(sessionId: String) {
        // A recreated composition can report the same session again. A restored
        // session in a new process, like an explicit login, gets one fresh check.
        if (lastLoginSessionId == sessionId) return
        lastLoginSessionId = sessionId
        if (scheduleStore.snoozeUntil > 0L) {
            // A failed login check must not leave its normal network retry muted.
            scheduleStore.clearSnooze()
            pendingLoginCheck = true
        }
        check()
    }

    fun check(manual: Boolean = false) {
        if (checkJob?.isActive == true) {
            if (manual) pendingManualFeedback = true
            return
        }
        val current = state.value
        val running = work?.takeIf { it.isActive }
        if (running != null) {
            if (manual) mutableState.update { it.copy(visible = true) }
            // Only interrupt polling. The OS download continues while the policy is checked.
            if (current.phase != UpdatePhase.DOWNLOADING || downloadId == null) return
            if (!manual && !pendingLoginCheck && !isAutomaticCheckDue(scheduleStore.load(), clock()) &&
                current.requiredUntil?.let { it <= clock() } != true
            ) return
        }
        pendingManualFeedback = false
        mutableState.update { it.copy(checking = true) }
        var manualFeedback = manual
        checkJob = viewModelScope.launch {
            try {
                running?.cancelAndJoin()
                if (withContext(Dispatchers.IO) { packages.trustedInstalledSigners().isEmpty() }) {
                    mutableReminder.value = null
                    manualFeedback = consumePendingManualFeedback(manualFeedback)
                    mutableState.value = UpdateUiState(
                        message = if (manualFeedback) packages.channelUnavailableMessage() else null,
                    )
                    return@launch
                }
                val restored = withContext(Dispatchers.IO) { restore() }
                val policy = restored.policy
                mutableReminder.value = restored.reminder
                // Only wait for local state at startup. A cached block takes effect before
                // composing any signed-in screens, even when an old APK is waiting.
                mutableState.update { old ->
                    when {
                        policy != null && old.offer != policy.offer && restored.download == null ->
                            UpdateUiState(UpdatePhase.AVAILABLE, policy.offer, visible = true,
                                checking = true, requiredUntil = policy.validUntil)
                        policy != null && old.offer?.required != true -> old.copy(restoring = true)
                        else -> old.copy(restoring = false)
                    }
                }
                while (true) {
                    manualFeedback = consumePendingManualFeedback(manualFeedback)
                    // A login reminder bypasses the interval without opting into manual feedback.
                    val checkNow = manualFeedback || restored.expired || pendingLoginCheck
                    val result = withContext(Dispatchers.IO) {
                        scheduler.check(checkNow, installedCode)
                    }
                    val skipped = result is UpdateCheckResult.Skipped
                    if (skipped && (pendingManualFeedback || pendingLoginCheck)) continue
                    manualFeedback = consumePendingManualFeedback(manualFeedback)
                    applyCheck(result, restored, manualFeedback)
                    // A login can also arrive while we read a restored download.
                    if (!skipped || !pendingLoginCheck) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                manualFeedback = consumePendingManualFeedback(manualFeedback)
                mutableState.update { old ->
                    val retained = if (old.requiredUntil?.let { it <= clock() } == true) UpdateUiState() else old
                    if (manualFeedback) retained.copy(message = CHECK_FAILURE) else retained
                }
            } finally {
                mutableState.update { it.copy(checking = false, restoring = false) }
                pendingManualFeedback = false
                pendingLoginCheck = false
                checkJob = null
            }
        }
    }

    private suspend fun applyCheck(result: UpdateCheckResult, restored: RestoredUpdate, manual: Boolean) {
        val response = (result as? UpdateCheckResult.Success)?.response
        if (response != null) mutableReminder.value = response.offer?.reminder()
        val policy = if (response != null) {
            withContext(Dispatchers.IO) { restoreRequiredPolicy() }
        } else {
            restored.policy?.takeIf { it.validUntil > clock() }
        }
        val saved = restored.download?.takeIf { downloadId != null }
        // Download metadata is never an authority for the forced flag. Match the actual
        // package before reusing bytes, even for a replacement with the same version code.
        val offer = when {
            response != null -> response.offer
            policy != null -> policy.offer
            else -> saved?.takeUnless { it.required }
        }
        val reuse = saved != null && offer != null && saved.code == offer.code &&
            saved.sha256 == offer.sha256 && saved.url == offer.url && saved.size == offer.size
        if (saved != null && !reuse) discardDownload(saved)
        val feedback = consumePendingManualFeedback(manual)
        val error = if (feedback && result == UpdateCheckResult.Failed) CHECK_FAILURE else null
        if (offer == null) {
            if (response != null || state.value.offer?.required == true || restored.expired) {
                mutableState.value = UpdateUiState(
                    message = error ?: if (feedback && response != null) "当前已是最新版本。" else null,
                )
            } else if (error != null) {
                mutableState.update { it.copy(message = error) }
            }
            return
        }
        if (reuse) {
            val id = requireNotNull(downloadId)
            if (saved != offer) withContext(Dispatchers.IO) { saveDownload(id, offer) }
            val status = readDownloadStatus(id)
            if (result is UpdateCheckResult.Skipped && pendingLoginCheck) return
            val show = offer.required || shouldShowRestoredDownload(
                consumePendingManualFeedback(feedback), status, scheduleStore.snoozeUntil, clock(),
            )
            if (!show) return
            if (status is UpdateDownload.Progress) scheduleStore.clearSnooze()
            val current = state.value
            if (current.phase == UpdatePhase.READY && status == UpdateDownload.Complete) {
                mutableState.value = current.copy(offer = offer, visible = true, requiredUntil = policy?.validUntil,
                    message = error)
            } else {
                work = viewModelScope.launch { monitor(offer, policy?.validUntil, status) }
            }
            return
        }
        if (response != null) event("available", offer)
        val wasFailed = response == null && state.value.phase == UpdatePhase.FAILED && state.value.offer == offer
        mutableState.value = UpdateUiState(
            phase = if (wasFailed) UpdatePhase.FAILED else UpdatePhase.AVAILABLE,
            offer = offer,
            visible = offer.required || feedback || !isUpdateSnoozed(scheduleStore.snoozeUntil, clock()),
            message = error ?: if (wasFailed) state.value.message else null,
            requiredUntil = policy?.validUntil,
        )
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
        val current = state.value
        val offer = current.offer ?: return
        if (current.checking || work?.isActive == true ||
            current.phase !in setOf(UpdatePhase.AVAILABLE, UpdatePhase.FAILED)
        ) return
        if (current.requiredUntil?.let { it <= clock() } == true) return check(manual = true)
        mutableState.value = current.copy(phase = UpdatePhase.DOWNLOADING, visible = true, message = null)
        work = viewModelScope.launch {
            try {
                downloadId = withContext(Dispatchers.IO) {
                    val id = packages.enqueue(offer)
                    if (!saveDownload(id, offer, clearSnooze = true)) {
                        packages.remove(id, offer)
                        throw IOException("Cannot record update download")
                    }
                    event("download_start", offer)
                    id
                }
                monitor(offer, current.requiredUntil)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(offer, "无法开始下载，请检查可用空间和网络。")
            }
        }
    }

    fun timeUntilRefresh(until: Long): Long = (until - clock()).coerceAtLeast(0)

    fun dismiss() {
        val current = state.value
        if (current.offer?.required == true) return
        if (current.phase in setOf(UpdatePhase.AVAILABLE, UpdatePhase.FAILED, UpdatePhase.READY)) {
            scheduleStore.snooze(clock() + DAY_MS)
        }
        mutableState.update { it.copy(visible = false, message = null) }
    }

    fun clearMessage() = mutableState.update { it.copy(message = null) }

    fun installIntent(): Intent? {
        val current = state.value
        val offer = current.offer ?: return null
        if (current.phase != UpdatePhase.READY || current.checking) return null
        if (current.requiredUntil?.let { it <= clock() } == true) {
            check(manual = true)
            return null
        }
        return packages.installIntent(offer).also {
            if (it.action != Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) event("install_click", offer)
        }
    }

    private data class RestoredUpdate(
        val policy: RequiredWindow?,
        val download: UpdateOffer?,
        val expired: Boolean,
        val reminder: UpdateReminder?,
    )

    private fun restoreRequiredPolicy(): RequiredWindow? =
        readRequiredWindow(prefs.getString(KEY_POLICY, null), installedCode, clock())

    private fun restore(): RestoredUpdate {
        @Suppress("DEPRECATION")
        val installed = getApplication<Application>().let { it.packageManager.getPackageInfo(it.packageName, 0) }
        @Suppress("DEPRECATION")
        installedCode = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        val previous = prefs.getLong("installedCode", installedCode)
        if (installedCode > previous) event("install_ok", from = previous, to = installedCode)
        if (!prefs.contains("installedCode") || previous != installedCode) {
            scheduler.resetForVersionChange()
            prefs.edit { putLong("installedCode", installedCode) }
        }
        val policy = restoreRequiredPolicy()
        val expired = policy == null && prefs.contains(KEY_POLICY)
        if (expired) prefs.edit(commit = true) { remove(KEY_POLICY) }
        downloadId = null
        val download = restoreDownload()
        val reminder = if (policy == null) scheduleStore.reminderFor(installedCode) ?: download?.reminder() else null
        return RestoredUpdate(policy, download, expired, reminder)
    }

    private fun saveDownload(id: Long, offer: UpdateOffer, clearSnooze: Boolean = false): Boolean {
        val saved = JSONObject().put("id", id).put("offer", offer.toSavedJson())
        // The enqueue caller needs commit's result to remove a download it cannot track.
        return prefs.edit().apply {
            putString("download", saved.toString())
            if (clearSnooze) remove("snoozeUntil")
        }.commit()
    }

    private fun restoreDownload(): UpdateOffer? {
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
        prefs.edit { remove("download") }
        return null
    }

    private suspend fun monitor(offer: UpdateOffer, validUntil: Long?, initial: UpdateDownload? = null) {
        val id = requireNotNull(downloadId)
        mutableState.value = UpdateUiState(UpdatePhase.DOWNLOADING, offer, visible = true, requiredUntil = validUntil)
        var progress = initial ?: readDownloadStatus(id)
        while (true) {
            when (progress) {
                is UpdateDownload.Progress -> {
                    val status = progress
                    mutableState.update {
                        it.copy(percent = status.percent, message = if (status.paused) "下载已暂停，等待网络恢复。" else null)
                    }
                    delay(750)
                    progress = readDownloadStatus(id)
                }
                UpdateDownload.Complete -> {
                    mutableState.update { it.copy(phase = UpdatePhase.VERIFYING, message = null) }
                    try {
                        withContext(Dispatchers.IO) { packages.stageAndVerify(id, offer, installedCode) }
                        event("download_ok", offer)
                        mutableState.value = UpdateUiState(UpdatePhase.READY, offer, visible = true, requiredUntil = validUntil)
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

    private suspend fun discardDownload(offer: UpdateOffer) {
        withContext(Dispatchers.IO) {
            downloadId?.let { runCatching { packages.remove(it, offer) } }
            prefs.edit { remove("download") }
        }
        downloadId = null
    }

    private suspend fun fail(offer: UpdateOffer, message: String) {
        discardDownload(offer)
        mutableState.update { it.copy(phase = UpdatePhase.FAILED, visible = true, percent = null, message = message) }
    }

    @Synchronized
    private fun event(name: String, offer: UpdateOffer? = null, from: Long = installedCode, to: Long? = offer?.code) {
        val previous = runCatching { JSONArray(prefs.getString("events", "[]")) }.getOrElse { JSONArray() }
        val next = JSONArray()
        for (index in (previous.length() - 49).coerceAtLeast(0) until previous.length()) next.put(previous.opt(index))
        next.put(JSONObject().put("event", name).put("fromCode", from)
            .put("toCode", to ?: JSONObject.NULL).put("ts", clock()))
        prefs.edit { putString("events", next.toString()) }
    }
}

private const val HOUR_MS = 60L * 60 * 1000
private const val DAY_MS = 24 * HOUR_MS
private const val CHECK_FAILURE = "暂时无法检查更新，请稍后重试。"
