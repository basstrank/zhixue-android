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

internal data class TaskDetailState(
    val task: DashboardTask? = null,
    val messages: List<DashboardTaskLog> = emptyList(),
    val failure: LoadState.Failed? = null,
) {
    fun tasks(listed: LoadState<List<DashboardTask>>?): LoadState<List<DashboardTask>> {
        if (task == null) return listed?.takeUnless { it == LoadState.Idle } ?: failure ?: LoadState.Idle
        val original = (listed as? LoadState.Ready)?.value?.firstOrNull { it.id == task.id }
        val shown = if (task.title == task.source.title && original != null) task.copy(title = original.title) else task
        return LoadState.Ready(listOf(shown))
    }

    fun withStatus(status: DashboardTask): TaskDetailState {
        val message = status.statusMessage
        val history = if (status.source == DashboardTaskSource.ZHIHUISHU &&
            message != null && message != messages.lastOrNull()?.message
        ) {
            (messages + DashboardTaskLog(status.updatedAt, null, message)).takeLast(50)
        } else {
            messages
        }
        return TaskDetailState(task = status, messages = history)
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
