package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskLog
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus

@Composable
internal fun DashboardTaskDetailScreen(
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
) {
    val task = (tasks as? LoadState.Ready)?.value?.firstOrNull { it.id == taskId }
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
            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(task?.title ?: source.title, style = MaterialTheme.typography.titleLarge)
                        if (task != null) {
                            val recordedProgress = task.status == DashboardTaskStatus.AWAITING_CONFIRMATION ||
                                (statusWarning != null && !task.status.terminal)
                            Text(source.title, style = MaterialTheme.typography.bodySmall)
                            Text(
                                task.status.label,
                                color = if (task.status == DashboardTaskStatus.FAILED) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.primary,
                            )
                            if (showStop) {
                                OutlinedButton(onClick = { confirmStop = true }, enabled = canStop) {
                                    Text(when {
                                        stopState == LoadState.Loading -> "正在发送结束请求…"
                                        anotherStopInProgress -> "正在结束另一任务"
                                        else -> "结束任务"
                                    })
                                }
                            }
                            if (!task.status.terminal) {
                                when (stopState) {
                                    is LoadState.Ready -> Text("结束请求已发送，等待服务端确认。")
                                    is LoadState.Failed -> Text(stopState.message, color = MaterialTheme.colorScheme.error)
                                    else -> Unit
                                }
                            }
                            if (recordedProgress) {
                                Text(task.progress?.let { "最近记录的进度 $it" } ?: "服务端暂无可确认的进度。")
                                task.currentItem?.let { Text("最近记录的章节 $it") }
                            } else {
                                task.progress?.let { Text("进度 $it") }
                                task.currentItem?.let { Text("当前内容 $it") }
                            }
                            if (!recordedProgress && task.status in setOf(DashboardTaskStatus.RUNNING, DashboardTaskStatus.PAUSED)) {
                                task.videoProgress?.let { video ->
                                    Text("当前视频 ${video.name}")
                                    Text("视频进度 ${video.elapsedSeconds.playbackTime()} / ${video.durationSeconds.playbackTime()}")
                                }
                            }
                            if (source != DashboardTaskSource.ZHIHUISHU) {
                                task.statusMessage?.let { message ->
                                    SelectionContainer { Text(message) }
                                }
                            }
                            task.updatedAt?.let {
                                if (recordedProgress) Text("服务端上次更新", style = MaterialTheme.typography.bodySmall)
                                RecordTime(it)
                            }
                        } else {
                            Text(when (tasks) {
                                is LoadState.Failed -> tasks.message
                                is LoadState.Ready -> "该任务已不在当前任务列表中。"
                                else -> "正在读取任务状态"
                            })
                        }
                        SelectionContainer { Text("任务编号 $taskId", style = MaterialTheme.typography.bodySmall) }
                        if (statusWarning != null && statusWarning != (tasks as? LoadState.Failed)?.message) {
                            Text(statusWarning, color = MaterialTheme.colorScheme.error)
                        }
                        OutlinedButton(
                            onClick = refreshTask,
                            enabled = tasks != LoadState.Loading && tasks != LoadState.Idle,
                        ) { Text("刷新任务状态") }
                    }
                }
            }
            if (source == DashboardTaskSource.ZHIHUISHU) {
                item { Text("执行消息", style = MaterialTheme.typography.titleMedium) }
                if (statusMessages.isEmpty()) {
                    item { SelectionContainer { Text(task?.statusMessage ?: "服务器暂无执行消息。") } }
                } else {
                    items(statusMessages) { TaskLogEntry(it) }
                }
            } else if (source.logPath == null) {
                item { Text("执行日志", style = MaterialTheme.typography.titleMedium) }
                item { Text("该平台暂未提供可在 App 查看执行日志的接口。") }
            } else {
                item { Text("执行日志", style = MaterialTheme.typography.titleMedium) }
                item {
                    OutlinedButton(onClick = refreshLogs, enabled = logs?.loading == false) {
                        Text("读取新日志")
                    }
                }
                val entries = logs?.entries.orEmpty()
                val notice = when {
                    logs == null || logs.loading -> "正在读取日志"
                    logs.message != null -> logs.message
                    entries.isEmpty() -> "暂无执行日志"
                    else -> null
                }
                if (notice != null) item { Text(notice) }
                items(entries) { TaskLogEntry(it) }
            }
        }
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
