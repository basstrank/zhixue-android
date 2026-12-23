package asia.iceleo.study.ui

import asia.iceleo.study.data.SIGN_SHARE_DEFAULT_TTL_MINUTES
import asia.iceleo.study.data.SIGN_SHARE_MAX_TTL_MINUTES
import asia.iceleo.study.data.SIGN_SHARE_MIN_TTL_MINUTES
import asia.iceleo.study.data.SignShareAccount
import asia.iceleo.study.data.SignShareLink
import asia.iceleo.study.data.SignSharePhoto
import asia.iceleo.study.data.SignSharePhotoInfo
import asia.iceleo.study.data.SignShareProgress
import java.time.Instant

/** Interval between two status reads while the panel is in the foreground. */
const val SIGN_SHARE_POLL_INTERVAL_MS = 3_000L

/** Delay used after the server rate limited a status read. */
const val SIGN_SHARE_RATE_LIMITED_DELAY_MS = 10_000L

private val terminalStatuses = setOf("expired", "revoked")
private val failureResults = setOf("failed", "error")

/**
 * State of one single-account sign share round.
 *
 * The share token, the full link and the picked photo only live here in memory: nothing in this
 * class is written to saved instance state, logs or persistent storage.
 */
data class SignShareState(
    val accounts: LoadState<List<SignShareAccount>> = LoadState.Idle,
    val selectedUsername: String? = null,
    val ttlText: String = SIGN_SHARE_DEFAULT_TTL_MINUTES.toString(),
    val dynamicQr: Boolean = true,
    val photo: SignSharePhoto? = null,
    val readingPhoto: Boolean = false,
    val photoError: String? = null,
    val photoInfo: LoadState<SignSharePhotoInfo> = LoadState.Idle,
    val link: SignShareLink? = null,
    val roundAccount: SignShareAccount? = null,
    val progress: SignShareProgress? = null,
    val creating: Boolean = false,
    /** A create request may have reached the server. It must not be repeated automatically. */
    val createUnconfirmed: Boolean = false,
    val revoking: Boolean = false,
    val revoked: Boolean = false,
    /** The link passed its own expiry on this device, or the server reported it gone. */
    val expired: Boolean = false,
    val linkRejected: Boolean = false,
    val historyRefresh: LoadState<Unit> = LoadState.Idle,
    val message: String? = null,
    val messageIsError: Boolean = false,
) {
    val selectedAccount: SignShareAccount?
        get() = (accounts as? LoadState.Ready)?.value?.firstOrNull { it.username == selectedUsername }

    val ttlMinutes: Int? get() = ttlText.trim().toIntOrNull()

    val formEditable: Boolean get() = link == null && !creating && !createUnconfirmed

    val isExpired: Boolean get() = expired || link?.expiresAt?.isAfter(Instant.now()) == false

    val linkUsable: Boolean
        get() = link != null && !revoked && !isExpired && !linkRejected && progress?.status !in terminalStatuses

    /** True once this round can no longer change, so polling stops and a new round may start. */
    val finished: Boolean
        get() = when {
            link == null -> false
            !linkUsable -> true
            else -> {
                val current = progress
                current != null && (
                    (current.allDone && !current.canRetry) ||
                        (current.status == "done" && !current.canRetry) ||
                        (current.resultStatus in failureResults && !current.canRetry)
                    )
            }
        }

    /** Only a live link that can still change is worth polling. */
    val pollable: Boolean get() = linkUsable && !finished

    /** The friend must scan a new code through the same link. */
    val awaitingRescan: Boolean
        get() = !finished && progress?.let { it.canRetry || it.status == "awaiting_new_qr" } == true

    val canCreate: Boolean
        get() = formEditable && !readingPhoto && photoError == null && selectedAccount?.hasPassword == true &&
            ttlMinutes?.let { it in SIGN_SHARE_MIN_TTL_MINUTES..SIGN_SHARE_MAX_TTL_MINUTES } == true

    val canRevoke: Boolean get() = linkUsable && !revoking && !finished
}
