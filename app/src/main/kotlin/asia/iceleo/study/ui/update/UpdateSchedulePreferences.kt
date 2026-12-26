package asia.iceleo.study.ui.update

import android.content.SharedPreferences
import androidx.core.content.edit
import asia.iceleo.study.data.update.UpdateResponse
import asia.iceleo.study.data.update.storedRequiredPolicy

internal const val KEY_POLICY = "requiredPolicy"
private const val KEY_INSTALL_ID = "installId"
private const val KEY_LAST_SUCCESS = "lastSuccessAt"
private const val KEY_INTERVAL_HOURS = "intervalHours"
private const val KEY_FAILURE_COUNT = "checkFailures"
private const val KEY_LAST_FAILURE = "lastFailureAt"
private const val KEY_SNOOZE = "snoozeUntil"
private const val KEY_LEGACY_LAST_CHECK = "lastCheck"

internal class UpdateSchedulePreferences(private val prefs: SharedPreferences) : UpdateScheduleStore {
    val snoozeUntil: Long get() = prefs.getLong(KEY_SNOOZE, 0L)

    override fun load(): UpdateScheduleState = UpdateScheduleState(
        installId = prefs.getString(KEY_INSTALL_ID, null)?.takeIf { it.isNotBlank() },
        lastSuccessAt = prefs.getLong(KEY_LAST_SUCCESS, 0L)
            .takeIf { prefs.contains(KEY_LAST_SUCCESS) && it > 0L },
        intervalHours = prefs.getInt(KEY_INTERVAL_HOURS, UPDATE_DEFAULT_INTERVAL_HOURS),
        failureCount = prefs.getInt(KEY_FAILURE_COUNT, 0).coerceAtLeast(0),
        lastFailureAt = prefs.getLong(KEY_LAST_FAILURE, 0L)
            .takeIf { prefs.contains(KEY_LAST_FAILURE) && it > 0L },
        snoozeUntil = snoozeUntil,
        legacyLastCheck = prefs.getLong(KEY_LEGACY_LAST_CHECK, 0L)
            .takeIf { prefs.contains(KEY_LEGACY_LAST_CHECK) },
    )

    override fun saveInstallId(installId: String) {
        prefs.edit { putString(KEY_INSTALL_ID, installId) }
    }

    override fun saveSchedule(state: UpdateScheduleState) {
        prefs.edit { writeSchedule(state) }
    }

    // Never persist a successful check interval without the corresponding policy.
    override fun saveSuccess(state: UpdateScheduleState, response: UpdateResponse) {
        val required = response.offer?.let {
            storedRequiredPolicy(it, state.intervalHours, requireNotNull(state.lastSuccessAt))
        }
        prefs.edit(commit = true) {
            writeSchedule(state)
            putString(KEY_POLICY, required)
            if (required != null || response.offer == null) remove(KEY_SNOOZE)
        }
    }

    private fun SharedPreferences.Editor.writeSchedule(state: UpdateScheduleState) {
        if (state.lastSuccessAt == null) remove(KEY_LAST_SUCCESS) else putLong(KEY_LAST_SUCCESS, state.lastSuccessAt)
        putInt(KEY_INTERVAL_HOURS, state.intervalHours.coerceIn(1, 168))
        if (state.failureCount <= 0) remove(KEY_FAILURE_COUNT) else putInt(KEY_FAILURE_COUNT, state.failureCount)
        if (state.lastFailureAt == null) remove(KEY_LAST_FAILURE) else putLong(KEY_LAST_FAILURE, state.lastFailureAt)
    }

    override fun clearLegacyLastCheck() {
        prefs.edit { remove(KEY_LEGACY_LAST_CHECK) }
    }

    fun snooze(deadline: Long) {
        prefs.edit { putLong(KEY_SNOOZE, deadline) }
    }

    override fun clearSnooze() {
        prefs.edit { remove(KEY_SNOOZE) }
    }
}
