package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.DashboardTaskLog
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.MAX_VISIBLE_TASK_LOGS
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

data class TaskLogs(
    val source: DashboardTaskSource,
    val taskId: String,
    val entries: List<DashboardTaskLog> = emptyList(),
    val cursor: Long = 0,
    val loading: Boolean = false,
    val message: String? = null,
) {
    fun matches(source: DashboardTaskSource, taskId: String): Boolean =
        this.source == source && this.taskId == taskId
}

/**
 * Appends one log page, dropping only the prefix that repeats the tail we already have.
 *
 * Cursors overlap in practice, so a page can repeat events that were already appended. Identical
 * events are legitimate in their own right, so only a real overlap is removed; a page that merely
 * repeats the same text without an overlapping boundary is kept as separate events.
 */
internal fun mergeTaskLogs(
    existing: List<DashboardTaskLog>,
    incoming: List<DashboardTaskLog>,
): List<DashboardTaskLog> {
    if (incoming.isEmpty()) return existing
    if (existing.isEmpty()) return incoming
    for (overlap in minOf(existing.size, incoming.size) downTo 1) {
        if (existing.takeLast(overlap) == incoming.take(overlap)) {
            return existing + incoming.drop(overlap)
        }
    }
    return existing + incoming
}

class TaskLogLoader(
    private val scope: CoroutineScope,
    private val api: StudyApi,
    private val currentLogs: () -> TaskLogs?,
    private val updateLogs: (StudySession, TaskLogs) -> Unit,
    private val onSessionExpired: (StudySession) -> Unit,
) {
    private var request: Job? = null
    private var readAfterCurrent = false

    fun cancel() {
        request?.cancel()
        readAfterCurrent = false
    }

    fun load(
        session: StudySession,
        source: DashboardTaskSource,
        taskId: String,
        more: Boolean = false,
        afterCurrent: Boolean = false,
    ) {
        if (source.logPath == null) return
        val previous = currentLogs()?.takeIf { it.matches(source, taskId) }
        if (previous?.loading == true) {
            if (afterCurrent) readAfterCurrent = true
            return
        }
        if (previous != null && !more) return
        cancel()
        val initial = (previous ?: TaskLogs(source, taskId)).copy(loading = true, message = null)
        updateLogs(session, initial)
        request = scope.launch {
            var loading = initial
            while (true) {
                val loaded = try {
                    val page = api.dashboardTaskLogs(session.accessToken, source, taskId, loading.cursor)
                    loading.copy(
                        entries = mergeTaskLogs(loading.entries, page.entries).takeLast(MAX_VISIBLE_TASK_LOGS),
                        cursor = page.cursor,
                        loading = false,
                    )
                } catch (error: StudyApiException) {
                    ensureActive()
                    if (error.problem == ApiProblem.SESSION_EXPIRED) {
                        onSessionExpired(session)
                        return@launch
                    }
                    loading.copy(loading = false, message = error.message)
                }
                ensureActive()
                if (currentLogs() != loading) return@launch
                if (!readAfterCurrent) {
                    updateLogs(session, loaded)
                    return@launch
                }
                readAfterCurrent = false
                // A final read that returns the same cursor and the same entries means the last page
                // is already complete; stop instead of polling the same page until the timeout.
                if (loaded == loading.copy(loading = false) && loaded.message == null) {
                    updateLogs(session, loaded)
                    return@launch
                }
                loading = loaded.copy(loading = true, message = null)
                updateLogs(session, loading)
            }
        }
    }
}
