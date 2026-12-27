package asia.iceleo.study.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.StudyPage
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

enum class TodayMetric(val label: String, val title: String, val empty: String) {
    DONE("今日完成", "今日完成的任务", "今天还没有完成的任务"),
    COURSES("剩余课程", "剩余课程明细", "暂无剩余课程"),
    SIGNS("待签到", "待签到活动", "暂无待签到活动"),
}

@Composable
internal fun TodayBoard(
    tasks: List<DashboardTask>,
    states: Map<DashboardTaskSource, LoadState<List<DashboardTask>>>,
    attendance: TodayAttendance,
    refresh: () -> Unit,
    syncIcve: () -> Unit,
    openTask: (DashboardTask) -> Unit,
    openPage: (StudyPage) -> Unit,
    openAnnouncements: () -> Unit,
    openWeeklyReport: () -> Unit,
    requestedMetric: TodayMetric?,
    metricHandled: () -> Unit,
) {
    val owner = LocalLifecycleOwner.current
    val now by produceState(ZonedDateTime.now(), owner, tasks, attendance) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = ZonedDateTime.now()
                delay(60_000L - System.currentTimeMillis() % 60_000L)
            }
        }
    }
    val missing = DashboardTaskSource.entries.filter { states[it] !is LoadState.Ready }
    val coursesMissing = missing - DashboardTaskSource.CHAOXING_ATTENDANCE
    val board = remember(tasks, attendance, now, coursesMissing) {
        todayOverview(tasks, attendance, now, coursesMissing.isEmpty())
    }
    val signsMissing = attendance.missingSources()
    val failures = listOf(attendance.classes, attendance.chats, attendance.icve).filterIsInstance<LoadState.Failed>()
    var detail by rememberSaveable { mutableStateOf<TodayMetric?>(null) }
    LaunchedEffect(requestedMetric) {
        if (requestedMetric != null) {
            detail = requestedMetric
            metricHandled()
        }
    }
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = colors.surface) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text("今日学习看板", style = MaterialTheme.typography.titleMedium)
                    Text("${now.monthValue}月${now.dayOfMonth}日", modifier = Modifier.padding(start = 8.dp),
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                TextButton(onClick = openWeeklyReport) { Text("学习周报") }
                IconButton(onClick = openAnnouncements) {
                    Icon(Icons.Outlined.Notifications, contentDescription = "网站公告", modifier = Modifier.heightIn(max = 20.dp))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TodayMetric.entries.forEach { metric ->
                    val (count, incomplete) = when (metric) {
                        TodayMetric.DONE -> board.completed.size.toLong() to missing.isNotEmpty()
                        TodayMetric.COURSES -> board.courseCount to coursesMissing.isNotEmpty()
                        TodayMetric.SIGNS -> board.pending.size.toLong() to signsMissing.isNotEmpty()
                    }
                    val shown = displayCount(count, incomplete)
                    val tint = when (metric) {
                        TodayMetric.DONE -> colors.tertiary
                        TodayMetric.COURSES -> colors.primary
                        TodayMetric.SIGNS -> colors.secondary
                    }
                    Surface(
                        onClick = { detail = metric }, modifier = Modifier.weight(1f),
                        color = tint.copy(alpha = 0.08f), shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(Modifier.padding(vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(shown, style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold, color = tint)
                            Text(metric.label, style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
                        }
                    }
                }
            }
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("预计完成时间", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
                Text(board.completionTime, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    val selected = detail ?: return
    val unavailable = when (selected) {
        TodayMetric.DONE -> missing.map { it.title }
        TodayMetric.COURSES -> coursesMissing.map { it.title }
        TodayMetric.SIGNS -> signsMissing
    }
    val close = { detail = null }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(selected.title) },
        confirmButton = { TextButton(onClick = close) { Text("关闭") } },
        dismissButton = { TextButton(onClick = refresh) { Text("刷新看板") } },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (unavailable.isNotEmpty()) {
                    item {
                        Text("尚未获取" + unavailable.joinToString("、") + "的数据。", color = colors.onSurfaceVariant)
                    }
                }
                if (selected == TodayMetric.SIGNS) {
                    if (failures.isNotEmpty()) item { Text(failures.first().message, color = colors.error) }
                    items(board.pending) { activity ->
                        val entry = activity.entry
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(entry.title, style = MaterialTheme.typography.titleSmall)
                            Text(listOfNotNull(activity.group, entry.type).joinToString(" · "))
                            entry.time?.let { RecordTime(it, if (activity.course == null) "截止" else "日期") }
                        }
                        HorizontalDivider()
                    }
                    if (board.pending.isEmpty() && unavailable.isEmpty()) {
                        item { Text(if (attendance.icve == LoadState.Idle) "学习通暂无待签到活动" else selected.empty) }
                    }
                    item {
                        TextButton(onClick = { close(); openPage(StudyPage.CHAOXING_ATTENDANCE) }) {
                            Text("打开学习通签到")
                        }
                        TextButton(onClick = syncIcve, enabled = attendance.icve != LoadState.Loading) {
                            Text(if (attendance.icve == LoadState.Loading) "正在同步智慧职教…" else "同步智慧职教今日签到")
                        }
                        if (attendance.icve != LoadState.Idle) {
                            TextButton(onClick = { close(); openPage(StudyPage.ICVE_ATTENDANCE) }) {
                                Text("打开智慧职教签到")
                            }
                        }
                    }
                } else {
                    val done = selected == TodayMetric.DONE
                    val rows = if (done) board.completed else board.remaining
                    if (!done) item { Text("统计进行中、排队中和已暂停的课程，按当前进度估算完成时间。") }
                    if (rows.isEmpty() && unavailable.isEmpty()) item { Text(selected.empty) }
                    items(rows) { task ->
                        val modifier = Modifier.fillMaxWidth()
                        Column(
                            (if (task.id == null) modifier else modifier.clickable(role = Role.Button) {
                                close()
                                openTask(task)
                            }).padding(vertical = 8.dp),
                        ) {
                            val title = task.currentCourse ?: task.title.takeUnless { it == task.source.title }
                                ?: task.id?.let { "任务 $it" } ?: task.source.title
                            Text(title, style = MaterialTheme.typography.titleSmall)
                            val batch = if (!done && task.remainingCourses > 1) "还剩 ${task.remainingCourses} 门" else null
                            Text(listOfNotNull(task.source.title, task.status.label, batch, task.progress).joinToString(" · "))
                            if (done) task.completedAt?.let { RecordTime(it, "完成") }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
    )
}
