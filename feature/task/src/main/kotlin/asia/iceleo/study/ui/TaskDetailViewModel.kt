package asia.iceleo.study.ui

import androidx.lifecycle.ViewModel
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskLog
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update

data class CourseTaskStop(val taskId: String, val result: LoadState<Unit>)

/** How long the reported progress may stay unchanged before the detail page warns about it. */
internal const val STALL_WARNING_MS = 120_000L

internal data class TaskDetailState(
    val task: DashboardTask? = null,
    val messages: List<DashboardTaskLog> = emptyList(),
    val failure: LoadState.Failed? = null,
    /** When the status was last read, success or not, so the page can show query freshness. */
    val lastQueriedAt: Long = 0L,
    /** When the server-reported progress last changed. */
    val progressChangedAt: Long = 0L,
) {
    fun tasks(listed: LoadState<List<DashboardTask>>?): LoadState<List<DashboardTask>> {
        if (task == null) return listed?.takeUnless { it == LoadState.Idle } ?: failure ?: LoadState.Idle
        val original = (listed as? LoadState.Ready)?.value?.firstOrNull { it.source == task.source && it.id == task.id }
        val sameStatus = original?.takeIf { it.status == task.status }
        val shown = if (original == null) task else task.copy(
            title = if (task.title == task.source.title) original.title else task.title,
            courseId = task.courseId ?: original.courseId,
            courseIds = task.courseIds.ifEmpty { original.courseIds },
            statusMessage = task.statusMessage ?: sameStatus?.statusMessage,
            failureCode = task.failureCode ?: sameStatus?.failureCode,
        )
        return LoadState.Ready(listOf(shown))
    }

    /** Elapsed time since the progress last moved, or null while the task is not running. */
    fun stalledFor(now: Long = lastQueriedAt): Long? {
        val current = task ?: return null
        if (current.status.terminal || progressChangedAt <= 0 || now <= progressChangedAt) return null
        return (now - progressChangedAt).takeIf { it >= STALL_WARNING_MS }
    }

    fun withStatus(status: DashboardTask, readAt: Long = System.currentTimeMillis()): TaskDetailState {
        val message = status.statusMessage
        val history = if (status.source == DashboardTaskSource.ZHIHUISHU &&
            message != null && message != messages.lastOrNull()?.message
        ) {
            (messages + DashboardTaskLog(status.updatedAt, null, message)).takeLast(50)
        } else {
            messages
        }
        val previous = task
        val moved = previous == null || previous.progress != status.progress || previous.status != status.status
        return TaskDetailState(
            task = status,
            messages = history,
            lastQueriedAt = readAt,
            progressChangedAt = when {
                progressChangedAt <= 0 -> readAt
                moved -> readAt
                else -> progressChangedAt
            },
        )
    }
}

internal class TaskDetailViewModel(
    private val source: DashboardTaskSource,
    private val readStatus: suspend () -> DashboardTask,
) : ViewModel() {
    constructor(
        api: StudyApi,
        session: StudySession,
        source: DashboardTaskSource,
        taskId: String,
    ) : this(source, { api.courseTaskStatus(session.accessToken, source, taskId) })

    private val mutableState = MutableStateFlow(TaskDetailState())
    val state = mutableState.asStateFlow()
    private val refresh = MutableStateFlow(0)

    fun refreshStatus() {
        refresh.update { it + 1 }
    }

    suspend fun observe(
        readLogs: (afterCurrent: Boolean) -> Unit,
        onSessionExpired: () -> Unit,
    ) {
        refresh.collectLatest {
            var missingCount = 0
            while (true) {
                try {
                    val status = readStatus()
                    currentCoroutineContext().ensureActive()
                    mutableState.update { it.withStatus(status) }
                    missingCount = 0
                } catch (error: StudyApiException) {
                    currentCoroutineContext().ensureActive()
                    if (error.problem == ApiProblem.SESSION_EXPIRED) {
                        onSessionExpired()
                        return@collectLatest
                    }
                    val missing = error.problem == ApiProblem.REJECTED && error.httpStatus == 404
                    missingCount = if (missing) missingCount + 1 else 0
                    val retry = when {
                        missing -> source == DashboardTaskSource.CHAOXING && missingCount < 3
                        error.problem == ApiProblem.RATE_LIMITED -> false
                        error.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED -> false
                        else -> true
                    }
                    val message = when {
                        !missing -> error.problem.message
                        retry -> "任务状态暂未同步，正在重试。"
                        else -> "服务器暂未找到此任务的状态，可手动刷新。"
                    }
                    mutableState.update { it.copy(failure = LoadState.Failed(message, error.problem)) }
                    if (!retry) return@collectLatest
                }
                val terminal = state.value.task?.status?.terminal == true
                if (source.logPath != null) readLogs(terminal)
                if (terminal) return@collectLatest
                delay(5_000)
            }
        }
    }
}
