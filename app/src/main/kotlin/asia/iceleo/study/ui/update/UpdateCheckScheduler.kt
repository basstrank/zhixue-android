package asia.iceleo.study.ui.update

import asia.iceleo.study.data.update.UpdateResponse
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex

internal const val UPDATE_DEFAULT_INTERVAL_HOURS = 24
internal const val UPDATE_FIRST_RETRY_DELAY_MS = 5L * 60_000
internal const val UPDATE_MAX_RETRY_DELAY_MS = 30L * 60_000
private const val UPDATE_MAX_CONSECUTIVE_FAILURES = 8
private const val UPDATE_MAX_INTERVAL_HOURS = 168
private const val HOUR_MS = 60L * 60_000
private const val DAY_MS = 24 * HOUR_MS

/**
 * Persisted update-check state.
 *
 * The last successful check and the consecutive-failure retry state are deliberately separate:
 * a failed request must never look like a successful check, and a manual failure after a recent
 * success must not inherit the success interval.
 */
internal data class UpdateScheduleState(
    val installId: String? = null,
    val lastSuccessAt: Long? = null,
    val intervalHours: Int = UPDATE_DEFAULT_INTERVAL_HOURS,
    val failureCount: Int = 0,
    val lastFailureAt: Long? = null,
    val snoozeUntil: Long = 0L,
    val legacyLastCheck: Long? = null,
)

internal interface UpdateScheduleStore {
    fun load(): UpdateScheduleState

    /** Persists only the install identifier, never the check-success timestamp. */
    fun saveInstallId(installId: String)

    /** Persists check scheduling state; the install id and the user's snooze are separate keys. */
    fun saveSchedule(state: UpdateScheduleState)

    fun saveSuccess(state: UpdateScheduleState, response: UpdateResponse) = saveSchedule(state)

    fun clearLegacyLastCheck()

    fun clearSnooze()
}

internal sealed interface UpdateCheckResult {
    data object Skipped : UpdateCheckResult
    data object InFlight : UpdateCheckResult
    data object Failed : UpdateCheckResult
    data class Success(val response: UpdateResponse) : UpdateCheckResult
}

internal fun retryDelayMillis(failureCount: Int): Long {
    val exponent = (failureCount.coerceAtLeast(1) - 1).coerceIn(0, 6)
    return (UPDATE_FIRST_RETRY_DELAY_MS shl exponent).coerceAtMost(UPDATE_MAX_RETRY_DELAY_MS)
}

internal fun isUpdateSnoozed(snoozeUntil: Long, now: Long): Boolean =
    snoozeUntil - now in 1..DAY_MS

internal fun isAutomaticCheckDue(state: UpdateScheduleState, now: Long): Boolean {
    // Snooze optional UI, not a new minimum version at the next server check.
    if (state.lastSuccessAt == null && state.failureCount == 0 && isUpdateSnoozed(state.snoozeUntil, now)) return false

    if (state.failureCount > 0) {
        val failedAt = state.lastFailureAt ?: return true
        // A wall-clock rollback must not strand the retry behind a future deadline.
        if (now < failedAt) return true
        return now - failedAt >= retryDelayMillis(state.failureCount)
    }

    val successAt = state.lastSuccessAt ?: return true
    if (now < successAt) return true
    val interval = state.intervalHours.coerceIn(1, UPDATE_MAX_INTERVAL_HOURS) * HOUR_MS
    return now - successAt >= interval
}

/**
 * Serializes update checks and owns the success/failure/backoff transition.
 *
 * Cancellation is deliberately rethrown before the failure branch so a coroutine cancelled while
 * a request is in flight is not persisted as a network failure.
 */
internal class UpdateCheckScheduler(
    private val store: UpdateScheduleStore,
    private val clock: () -> Long,
    private val fetch: suspend (installedCode: Long, installId: String) -> UpdateResponse,
    private val newInstallId: () -> String = { UUID.randomUUID().toString() },
) {
    private val gate = Mutex()

    suspend fun check(manual: Boolean, installedCode: Long): UpdateCheckResult {
        if (!gate.tryLock()) return UpdateCheckResult.InFlight
        try {
            var state = store.load()
            if (state.legacyLastCheck != null) {
                // Older builds might have saved a timestamp captured before a failed request.
                // It cannot prove a successful check, so discard it without touching other prefs.
                store.clearLegacyLastCheck()
                state = state.copy(legacyLastCheck = null)
            }
            val startedAt = clock()
            if (!manual && !isAutomaticCheckDue(state, startedAt)) return UpdateCheckResult.Skipped

            val installId = state.installId ?: newInstallId().also { store.saveInstallId(it) }
            val response = try {
                fetch(installedCode, installId)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                store.saveSchedule(
                    state.copy(
                        failureCount = (state.failureCount + 1).coerceAtMost(UPDATE_MAX_CONSECUTIVE_FAILURES),
                        lastFailureAt = clock(),
                    ),
                )
                return UpdateCheckResult.Failed
            }

            store.saveSuccess(
                state.copy(
                    lastSuccessAt = clock(),
                    intervalHours = response.intervalHours.coerceIn(1, UPDATE_MAX_INTERVAL_HOURS),
                    failureCount = 0,
                    lastFailureAt = null,
                ),
                response,
            )
            return UpdateCheckResult.Success(response)
        } finally {
            gate.unlock()
        }
    }

    /** A new APK version starts from a clean check window but keeps the stable install identifier. */
    fun resetForVersionChange() {
        val state = store.load()
        store.clearLegacyLastCheck()
        store.clearSnooze()
        store.saveSchedule(
            state.copy(
                lastSuccessAt = null,
                intervalHours = UPDATE_DEFAULT_INTERVAL_HOURS,
                failureCount = 0,
                lastFailureAt = null,
            ),
        )
    }
}
