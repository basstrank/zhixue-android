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
import asia.iceleo.study.data.update.checkForUpdate
import asia.iceleo.study.data.update.parseUpdateResponse
import asia.iceleo.study.data.update.toSavedJson
import java.io.IOException
import java.util.UUID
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
)

internal class UpdateViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("app_update", 0)
    private val packages = UpdatePackage(app)
    private val mutableState = MutableStateFlow(UpdateUiState())
    val state = mutableState.asStateFlow()
    private var work: Job? = null
    private var installedCode = 0L
    private var downloadId: Long? = null
    private var manualFeedback = false

    fun check(manual: Boolean = false) {
        val current = state.value
        if (manual) {
            manualFeedback = true
            if (current.phase in setOf(UpdatePhase.DOWNLOADING, UpdatePhase.VERIFYING, UpdatePhase.READY)) {
                mutableState.update { it.copy(visible = true) }
                manualFeedback = false
                return
            }
        }
        if (current.phase == UpdatePhase.READY) return
        if (work?.isActive == true) return
        work = viewModelScope.launch {
            try {
                // The update channel needs a trustworthy anchor: the configured fingerprint in
                // release builds, or the installed certificate while verifying a debug build.
                if (withContext(Dispatchers.IO) { packages.trustedInstalledSigners().isEmpty() }) {
                    if (manualFeedback) {
                        mutableState.update { it.copy(message = packages.channelUnavailableMessage()) }
                    }
                    return@launch
                }
                val restored = withContext(Dispatchers.IO) { restore() }
                if (restored != null) {
                    manualFeedback = false
                    monitor(restored)
                    return@launch
                }
                val now = System.currentTimeMillis()
                val elapsed = now - prefs.getLong("lastCheck", 0)
                val interval = prefs.getInt("intervalHours", 24) * HOUR_MS
                val snoozed = prefs.getLong("snoozeUntil", 0) - now in 1..DAY_MS
                if (!manualFeedback && (snoozed || elapsed in 0 until interval)) return@launch
                val response = withContext(Dispatchers.IO) {
                    val installId = prefs.getString("installId", null) ?: UUID.randomUUID().toString()
                    prefs.edit().putString("installId", installId).putLong("lastCheck", now).apply()
                    event("check")
                    checkForUpdate(installedCode, installId)
                }
                prefs.edit().putInt("intervalHours", response.intervalHours).apply()
                val offer = response.offer
                if (offer != null) {
                    event("available", offer)
                    mutableState.value = UpdateUiState(UpdatePhase.AVAILABLE, offer, visible = true)
                } else {
                    mutableState.value = UpdateUiState(
                        message = if (manualFeedback) "当前已是最新版本。" else null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (manualFeedback) mutableState.update { it.copy(message = "暂时无法检查更新，请稍后重试。") }
            } finally {
                manualFeedback = false
            }
        }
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
                    if (!prefs.edit().putString("download", saved.toString()).commit()) {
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
        if (current.phase == UpdatePhase.AVAILABLE || current.phase == UpdatePhase.FAILED) {
            prefs.edit().putLong("snoozeUntil", System.currentTimeMillis() + DAY_MS).apply()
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

    private fun restore(): UpdateOffer? {
        @Suppress("DEPRECATION")
        val installed = getApplication<Application>().let { it.packageManager.getPackageInfo(it.packageName, 0) }
        @Suppress("DEPRECATION")
        installedCode = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        val previous = prefs.getLong("installedCode", installedCode)
        if (installedCode > previous) event("install_ok", from = previous, to = installedCode)
        if (!prefs.contains("installedCode") || previous != installedCode) {
            prefs.edit().putLong("installedCode", installedCode).remove("lastCheck").remove("snoozeUntil").apply()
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
            .put("toCode", to ?: JSONObject.NULL).put("ts", System.currentTimeMillis()))
        prefs.edit().putString("events", next.toString()).apply()
    }
}

private const val HOUR_MS = 60L * 60 * 1000
private const val DAY_MS = 24 * HOUR_MS
