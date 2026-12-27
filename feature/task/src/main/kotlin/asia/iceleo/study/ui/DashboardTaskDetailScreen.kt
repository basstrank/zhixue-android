package asia.iceleo.study.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskLog
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import kotlinx.coroutines.launch

@Composable
fun DashboardTaskDetailScreen(
    source: DashboardTaskSource,
    taskId: String,
    tasks: LoadState<List<DashboardTask>>,
    logs: TaskLogs?,
    refreshTask: () -> Unit,
    refreshLogs: () -> Unit,
    statusMessages: List<DashboardTaskLog> = emptyList(),
    statusWarning: String? = null,
    stopTask: (() -> Unit)? = null,
    stopState: LoadState<Unit> = LoadState.Idle,
    anotherStopInProgress: Boolean = false,
    /** Time of the most recent status query, shown so a stale reading is recognisable. */
    lastQueriedAt: Long? = null,
    /** How long the reported progress has not moved, once it exceeds the warning threshold. */
    stalledForMs: Long? = null,
    loginRequired: Boolean = false,
    reauthorized: Boolean = false,
    authorize: (() -> Unit)? = null,
    openWallet: (() -> Unit)? = null,
    openHistory: (() -> Unit)? = null,
    retry: ((DashboardTask) -> Unit)? = null,
    checking: Boolean = false,
    checkError: String? = null,
) {
    val task = (tasks as? LoadState.Ready)?.value?.firstOrNull { it.id == taskId }
    val issue = taskIssue(task, logs?.entries.orEmpty(), loginRequired)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val showStop = stopTask != null && task != null && !task.status.terminal && task.status != DashboardTaskStatus.STOPPING
    val canStop = showStop && !anotherStopInProgress && (stopState == LoadState.Idle || stopState is LoadState.Failed)
    var confirmStop by rememberSaveable(taskId) { mutableStateOf(false) }
    if (confirmStop && canStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("结束当前任务？") },
            text = { Text("结束后任务将停止处理剩余内容。已记录的进度和日志仍可查看。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    stopTask?.invoke()
                }) { Text("确认结束") }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) { Text("暂不结束") }
            },
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = list,
            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                val colors = MaterialTheme.colorScheme
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = colors.surface),
                ) {
                    Column(
                        modifier = Modifier.animateContentSize().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (task != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    source.title,
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.onSurfaceVariant,
                                )
                                TaskStatusBadge(task.status)
                            }
                        }
                        Text(
                            task?.title ?: source.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (task != null) {
                            if (!task.status.terminal) {
                                when (stopState) {
                                    is LoadState.Ready -> Text("结束请求已发送，等待服务端确认。")
                                    is LoadState.Failed -> Text(stopState.message, color = MaterialTheme.colorScheme.error)
                                    else -> Unit
                                }
                            }
                            TaskProgress(task, statusWarning)
                        } else {
                            if (tasks == LoadState.Loading || tasks == LoadState.Idle) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            Text(when (tasks) {
                                is LoadState.Failed -> tasks.message
                                is LoadState.Ready -> "该任务已不在当前任务列表中。"
                                else -> "正在读取任务状态"
                            })
                        }
                        SelectionContainer {
                            Text(
                                "任务编号 $taskId",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        if (statusWarning != null && statusWarning != (tasks as? LoadState.Failed)?.message) {
                            Text(statusWarning, color = MaterialTheme.colorScheme.error)
                        }
                        if (task != null && !task.status.terminal) {
                            val stalled = stalledForMs
                            if (stalled != null) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = MaterialTheme.shapes.small,
                                    color = colors.tertiaryContainer,
                                    contentColor = colors.onTertiaryContainer,
                                ) {
                                    Text(
                                        "进度已 ${stalled / 60_000} 分钟没有变化。服务端仍报告“${task.status.label}”，" +
                                            "可刷新状态、查看下方日志或结束任务。",
                                        Modifier.padding(12.dp),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                            lastQueriedAt?.let { DeviceRecordTime(it, label = "最近查询") }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = refreshTask,
                                enabled = tasks != LoadState.Loading && tasks != LoadState.Idle,
                                modifier = Modifier.weight(1f),
                            ) { Text("刷新任务状态") }
                            if (showStop) {
                                TextButton(
                                    onClick = { confirmStop = true },
                                    enabled = canStop,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        when {
                                            stopState == LoadState.Loading -> "正在发送结束请求…"
                                            anotherStopInProgress -> "正在结束另一任务"
                                            else -> "结束任务"
                                        },
                                        color = if (canStop) colors.error else colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (issue != null) item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val resolved = issue == TaskIssue.LOGIN && reauthorized && !loginRequired
                        Text(if (resolved) "平台已重新授权" else issue.title, style = MaterialTheme.typography.titleMedium)
                        Text(if (resolved) "原任务未自动重启，请先核对任务记录。" else issue.hint,
                            style = MaterialTheme.typography.bodyMedium)
                        checkError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (issue == TaskIssue.LOGIN && !resolved && authorize != null) {
                                OutlinedButton(onClick = authorize) { Text("重新授权") }
                            } else if (issue == TaskIssue.FUNDS && openWallet != null) {
                                OutlinedButton(onClick = openWallet) { Text("打开 R 点钱包") }
                            } else if (task?.status == DashboardTaskStatus.FAILED && task.retryCourseId() != null &&
                                issue != TaskIssue.ACTIVE && retry != null
                            ) {
                                OutlinedButton(onClick = { retry(task) }, enabled = !checking) {
                                    Text(if (checking) "核对记录中…" else "返回课程重试")
                                }
                            }
                            if (openHistory != null) {
                                TextButton(onClick = openHistory) { Text("查看任务记录") }
                            }
                            TextButton(onClick = {
                                if (source.logPath != null && logs?.loading == false) refreshLogs()
                                scope.launch { list.animateScrollToItem(2) }
                            }) { Text(if (source.logPath == null) "查看执行消息" else "查看日志") }
                        }
                    }
                }
            }
            if (source == DashboardTaskSource.ZHIHUISHU) {
                item { SectionTitle("执行消息") }
                if (statusMessages.isEmpty()) {
                    item { SelectionContainer { Text(task?.statusMessage ?: "服务器暂无执行消息。") } }
                } else {
                    items(statusMessages) { TaskLogEntry(it) }
                }
            } else if (source.logPath == null) {
                item { SectionTitle("执行日志") }
                item { Text("该平台暂未提供可在 App 查看执行日志的接口。") }
            } else {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SectionTitle("执行日志")
                        TextButton(onClick = refreshLogs, enabled = logs?.loading == false) {
                            Text("读取新日志")
                        }
                    }
                }
                val entries = logs?.entries.orEmpty()
                when {
                    logs == null || logs.loading -> item { LoadingMessage("正在读取日志") }
                    logs.message != null -> item { Text(logs.message, color = MaterialTheme.colorScheme.error) }
                    entries.isEmpty() -> item { Text("暂无执行日志") }
                }
                items(entries) { TaskLogEntry(it) }
            }
        }
    }
}

@Composable
private fun TaskProgress(task: DashboardTask, statusWarning: String?) {
    val recorded = task.status == DashboardTaskStatus.AWAITING_CONFIRMATION ||
        (statusWarning != null && !task.status.terminal)
    task.progress?.let {
        Text(
            if (recorded) "最近记录的进度 $it" else "进度 $it",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
    if (recorded && task.progress == null) Text("服务端暂无可确认的进度。")
    task.progressFraction?.let {
        StudyProgressBar(
            progress = it,
            color = if (recorded) MaterialTheme.colorScheme.onSurfaceVariant else task.status.color,
        )
    }
    task.currentItem?.let {
        Text(if (recorded) "最近记录的章节 $it" else "当前内容 $it")
    }
    if (!recorded && task.status in setOf(DashboardTaskStatus.RUNNING, DashboardTaskStatus.PAUSED)) {
        task.videoProgress?.let { video ->
            Text("当前视频 ${video.name}")
            Text("视频进度 ${video.elapsedSeconds.playbackTime()} / ${video.durationSeconds.playbackTime()}")
        }
    }
    if (task.source != DashboardTaskSource.ZHIHUISHU) {
        task.statusMessage?.let { message ->
            SelectionContainer { Text(message) }
        }
    }
    task.updatedAt?.let {
        if (recorded) Text("服务端上次更新", style = MaterialTheme.typography.bodySmall)
        RecordTime(it)
    }
}

private fun Int.playbackTime(): String = "${this / 60}:${(this % 60).toString().padStart(2, '0')}"

@Composable
private fun TaskLogEntry(entry: DashboardTaskLog) {
    val label = when (entry.level?.lowercase()) {
        "error", "critical", "fatal" -> "错误"
        "warn", "warning" -> "警告"
        else -> null
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            entry.timestamp?.let { RecordTime(it) }
            if (label != null) {
                Text(label, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
            }
            SelectionContainer { Text(entry.message) }
        }
    }
}
