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
                        entries = (loading.entries + page.entries).takeLast(MAX_VISIBLE_TASK_LOGS),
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
                loading = loaded.copy(loading = true, message = null)
                updateLogs(session, loading)
            }
        }
    }
}
