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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
) {
    val task = (tasks as? LoadState.Ready)?.value?.firstOrNull { it.id == taskId }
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
                            Text(source.title, style = MaterialTheme.typography.bodySmall)
                            Text(
                                task.status.label,
                                color = if (task.status == DashboardTaskStatus.FAILED) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.primary,
                            )
                            task.progress?.let { Text("进度 $it") }
                            task.currentItem?.let { Text("当前内容 $it") }
                            task.updatedAt?.let { RecordTime(it) }
                        } else {
                            Text(when (tasks) {
                                is LoadState.Failed -> tasks.message
                                is LoadState.Ready -> "该任务已不在当前任务列表中。"
                                else -> "正在读取任务状态"
                            })
                        }
                        SelectionContainer { Text("任务编号 $taskId", style = MaterialTheme.typography.bodySmall) }
                        if (task != null && statusWarning != null) {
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
