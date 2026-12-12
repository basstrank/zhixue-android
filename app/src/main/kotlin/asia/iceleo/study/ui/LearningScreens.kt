package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.LessonEntry
import asia.iceleo.study.data.serverInstant
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun CoursesScreen(
    courses: LoadState<List<CourseEntry>>,
    chooseForAttendance: Boolean,
    refresh: () -> Unit,
    openCourse: (String) -> Unit,
    cachedAtMillis: Long? = null,
    openTasks: (() -> Unit)? = null,
) {
    LearningList(if (chooseForAttendance) "选择课程" else "课程列表", courses, refresh) {
        if (openTasks != null) item { OutlinedButton(onClick = openTasks) { Text("任务记录") } }
        if (courses is LoadState.Ready && cachedAtMillis != null) {
            item {
                val savedAt = Instant.ofEpochMilli(cachedAtMillis).atZone(ZoneId.systemDefault())
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = "离线缓存 · 保存于 ${savedAt.format(CourseCacheTimeFormat)}",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
        when (courses) {
            is LoadState.Ready -> if (courses.value.isEmpty()) {
                item { Text("暂无课程") }
            } else {
                val groups = courses.value.groupBy { it.group }
                groups.forEach { (group, entries) ->
                    if (group != null || groups.size > 1) {
                        item { LearningGroupTitle(group ?: "未分组") }
                    }
                    items(entries) { course ->
                        val key = course.detailKey
                        if (key == null) {
                            OutlinedCard(Modifier.fillMaxWidth()) { CourseSummary(course) }
                        } else {
                            OutlinedCard(
                                onClick = { openCourse(key) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { CourseSummary(course, opensCourse = true) }
                        }
                    }
                }
            }
            else -> loadStatus(courses, refresh)
        }
    }
}

private val CourseCacheTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

@Composable
internal fun ChaoxingAttendanceScreen(
    records: LoadState<List<AttendanceEntry>>,
    refresh: () -> Unit,
    pending: LoadState<List<AttendanceEntry>> = LoadState.Idle,
    submission: AttendanceSubmission? = null,
    openAttendance: ((AttendanceEntry) -> Unit)? = null,
) {
    LearningList("待签到活动", if (pending is LoadState.Ready || records is LoadState.Ready) LoadState.Ready(Unit) else pending, refresh) {
        if (submission != null) item { AttendanceFeedback(submission) }
        if (pending is LoadState.Ready) {
            attendanceItems(pending.value, "暂无待签到活动", openAttendance, submission)
        } else {
            loadStatus(pending, refresh)
        }
        item { LearningGroupTitle("签到历史") }
        if (records is LoadState.Ready) {
            attendanceItems(records.value, "暂无签到历史")
        } else {
            loadStatus(records, refresh)
        }
    }
}

@Composable
internal fun AttendanceActivityScreen(
    title: String,
    activities: LoadState<List<AttendanceEntry>>,
    refresh: () -> Unit,
    submission: AttendanceSubmission?,
    openAttendance: (AttendanceEntry) -> Unit,
    header: (@Composable () -> Unit)? = null,
) {
    LearningList(title, activities, refresh, header) {
        if (submission != null) item { AttendanceFeedback(submission) }
        if (activities is LoadState.Ready) {
            attendanceItems(activities.value, "暂无待签到活动", openAttendance, submission)
        } else {
            loadStatus(activities, refresh)
        }
    }
}

@Composable
internal fun ChaoxingAttendanceHistoryScreen(
    records: LoadState<List<AttendanceEntry>>,
    refresh: () -> Unit,
    openTasks: () -> Unit,
) {
    LearningList("签到记录", records, refresh, header = {
        OutlinedButton(onClick = openTasks) { Text("后台任务历史") }
    }) {
        if (records is LoadState.Ready) {
            val zone = ZoneId.systemDefault()
            val today = java.time.LocalDate.now(zone)
            val todaysRecords = records.value.filter { record ->
                record.time?.let(::serverInstant)?.atZone(zone)?.toLocalDate() == today
            }
            val signed = todaysRecords.count { it.status == AttendanceStatus.SIGNED }
            val failed = todaysRecords.count { it.status == AttendanceStatus.FAILED }
            item { Text("今日 ${todaysRecords.size} 条，成功 $signed 条，失败 $failed 条") }
            attendanceItems(records.value, "暂无签到历史")
        } else {
            loadStatus(records, refresh)
        }
    }
}

@Composable
internal fun CourseLookupScreen(catalog: LoadState<List<CourseEntry>>, retry: () -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
    ) {
        if (catalog is LoadState.Ready) {
            item { Text("课程列表已更新，请返回后重新选择。") }
        } else {
            loadStatus(catalog, retry)
        }
    }
}

@Composable
internal fun CourseDetailScreen(
    course: CourseEntry,
    content: LoadState<CourseContent>,
    attendance: Boolean,
    refresh: () -> Unit,
    taskControls: (@Composable () -> Unit)? = null,
    attendanceSubmission: AttendanceSubmission? = null,
    openAttendance: ((AttendanceEntry) -> Unit)? = null,
) {
    LearningList(
        title = if (attendance) "签到活动" else "课程内容",
        loadState = content,
        refresh = refresh,
        header = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedCard(Modifier.fillMaxWidth()) { CourseSummary(course) }
                taskControls?.invoke()
            }
        },
    ) {
        if (attendanceSubmission != null) item { AttendanceFeedback(attendanceSubmission) }
        when (val value = (content as? LoadState.Ready)?.value) {
            is CourseContent.Attendance -> attendanceItems(
                value.entries.sortedBy { it.target == null }, "这门课暂无签到活动", openAttendance, attendanceSubmission,
            )
            is CourseContent.Lessons -> lessonItems(value.entries)
            null -> loadStatus(content, refresh)
        }
    }
}

@Composable
internal fun CourseTaskHistoryScreen(
    title: String,
    tasks: LoadState<List<DashboardTask>>,
    refresh: () -> Unit,
    open: (String) -> Unit,
    confirmMissing: (() -> Unit)? = null,
) {
    LearningList(title, tasks, refresh) {
        if (tasks is LoadState.Ready) {
            if (tasks.value.isEmpty()) item { Text("暂无任务记录") }
            items(tasks.value) { task -> DashboardTaskCard(task) { task.id?.let(open) } }
            if (confirmMissing != null) {
                item { OutlinedButton(onClick = confirmMissing) { Text("已核对，本次任务未创建，返回课程") } }
            }
        } else {
            loadStatus(tasks, refresh)
        }
    }
}

@Composable
private fun LearningList(
    title: String,
    loadState: LoadState<*>,
    refresh: () -> Unit,
    header: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (header != null) item { header() }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (loadState is LoadState.Ready) TextButton(onClick = refresh) { Text("刷新") }
            }
        }
        content()
    }
}

private fun LazyListScope.loadStatus(state: LoadState<*>, retry: () -> Unit) {
    when (state) {
        LoadState.Idle, LoadState.Loading -> item {
            Row(
                Modifier.padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("正在读取")
            }
        }
        is LoadState.Failed -> item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(state.message)
                OutlinedButton(onClick = retry) { Text("重试") }
            }
        }
        is LoadState.Ready -> Unit
    }
}

@Composable
private fun CourseSummary(course: CourseEntry, opensCourse: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(course.title, fontWeight = FontWeight.SemiBold)
            val details = listOfNotNull(course.className, course.teacher).filter { it != course.title }
            if (details.isNotEmpty()) LearningDescription(details.joinToString(" · "))
        }
        if (opensCourse) Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
    }
}

private fun LazyListScope.lessonItems(lessons: List<LessonEntry>) {
    if (lessons.isEmpty()) item { Text("暂无章节或课件") }
    var previousSection: String? = null
    lessons.forEach { lesson ->
        val section = lesson.section
        if (section != null && section != previousSection) item { LearningGroupTitle(section) }
        previousSection = section
        item {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(lesson.title)
                    val progress = when {
                        lesson.progress != null -> "学习进度 ${lesson.progress}%"
                        lesson.finished == true -> "已完成"
                        lesson.finished == false -> "未完成"
                        else -> null
                    }
                    val detail = listOfNotNull(lesson.format, progress).joinToString(" · ")
                    if (detail.isNotEmpty()) LearningDescription(detail)
                }
            }
        }
    }
}

private fun LazyListScope.attendanceItems(
    records: List<AttendanceEntry>,
    emptyMessage: String,
    openAttendance: ((AttendanceEntry) -> Unit)? = null,
    submission: AttendanceSubmission? = null,
) {
    if (records.isEmpty()) item { Text(emptyMessage) }
    items(records) { record ->
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(record.title, fontWeight = FontWeight.SemiBold)
                record.type?.takeIf { it != record.title }?.let { LearningDescription(it) }
                record.time?.let { RecordTime(it) }
                Text(
                    record.status.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = when (record.status) {
                        AttendanceStatus.SIGNED -> MaterialTheme.colorScheme.primary
                        AttendanceStatus.FAILED -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                val target = record.target
                if (openAttendance != null && record.status == AttendanceStatus.NOT_SIGNED) {
                    if (target != null) {
                        OutlinedButton(
                            enabled = submission?.result != LoadState.Loading && submission?.blocks(target) != true,
                            onClick = { openAttendance(record) },
                        ) { Text("提交签到") }
                    } else {
                        LearningDescription("请在对应平台确认活动要求。")
                    }
                }
            }
        }
    }
}

@Composable
private fun LearningGroupTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun LearningDescription(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
