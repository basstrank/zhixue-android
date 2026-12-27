package asia.iceleo.study.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun DashboardTaskDetailRoute(
    source: DashboardTaskSource,
    taskId: String,
    session: StudySession,
    api: StudyApi,
    listedTasks: LoadState<List<DashboardTask>>?,
    logs: TaskLogs?,
    stop: CourseTaskStop?,
    refreshTasks: () -> Unit,
    loadLogs: (DashboardTaskSource, String, Boolean, Boolean) -> Unit,
    stopTask: (String) -> Unit,
    onSessionExpired: (StudySession) -> Unit,
    authorize: () -> Unit,
    openWallet: () -> Unit,
    openHistory: () -> Unit,
    openCourse: (String) -> Unit,
    reauthorized: Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val model = viewModel<TaskDetailViewModel>(key = "${System.identityHashCode(session)}:${source.name}:$taskId") {
        TaskDetailViewModel(api, session, source, taskId)
    }
    val state by model.state.collectAsStateWithLifecycle()
    val canStop = source == DashboardTaskSource.CHAOXING
    val stopState = stop?.takeIf { canStop && it.taskId == taskId }?.result ?: LoadState.Idle
    LaunchedEffect(model) {
        if (listedTasks == null) refreshTasks()
        if (source.logPath != null) loadLogs(source, taskId, false, false)
    }
    LaunchedEffect(stopState) {
        if (stopState is LoadState.Ready || stopState is LoadState.Failed) model.refreshStatus()
    }
    if (source.statusPath != null) {
        LaunchedEffect(model, lifecycle, session) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.observe(
                    readLogs = { afterCurrent -> loadLogs(source, taskId, true, afterCurrent) },
                    onSessionExpired = { onSessionExpired(session) },
                )
            }
        }
    }
    val scope = rememberCoroutineScope()
    var checking by remember(model) { mutableStateOf(false) }
    var checkError by remember(model, reauthorized) { mutableStateOf<String?>(null) }
    var needsLogin by remember(model, reauthorized) { mutableStateOf(false) }
    DashboardTaskDetailScreen(
        source = source,
        taskId = taskId,
        tasks = state.tasks(listedTasks),
        logs = logs?.takeIf { it.matches(source, taskId) },
        refreshTask = if (source.statusPath != null) model::refreshStatus else refreshTasks,
        refreshLogs = { loadLogs(source, taskId, true, false) },
        statusMessages = state.messages,
        statusWarning = state.failure?.message,
        stopTask = if (canStop) ({ stopTask(taskId) }) else null,
        stopState = stopState,
        anotherStopInProgress = stop != null && stop.taskId != taskId && stop.result == LoadState.Loading,
        lastQueriedAt = state.lastQueriedAt.takeIf { it > 0 },
        stalledForMs = state.stalledFor(),
        loginRequired = needsLogin || state.failure?.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED,
        reauthorized = reauthorized,
        authorize = authorize,
        openWallet = openWallet,
        openHistory = openHistory,
        checking = checking,
        checkError = checkError,
        retry = { task ->
            val id = task.retryCourseId()
            if (id != null && !checking) {
                checking = true
                checkError = null
                // Navigation must resume on Android's main thread after the history request.
                scope.launch(Dispatchers.Main.immediate) {
                    try {
                        val records = api.dashboardTasks(session.accessToken, source)
                        checkError = retryBlock(task, records)
                        if (checkError == null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            openCourse(id)
                        }
                    } catch (error: StudyApiException) {
                        when (error.problem) {
                            ApiProblem.SESSION_EXPIRED -> onSessionExpired(session)
                            ApiProblem.PLATFORM_LOGIN_REQUIRED -> needsLogin = true
                            else -> checkError = "无法核对任务记录。${error.problem.message}"
                        }
                    } finally {
                        checking = false
                    }
                }
            }
        },
    )
}
