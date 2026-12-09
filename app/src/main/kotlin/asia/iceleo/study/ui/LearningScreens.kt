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
import asia.iceleo.study.data.LessonEntry

@Composable
internal fun CoursesScreen(
    courses: LoadState<List<CourseEntry>>,
    chooseForAttendance: Boolean,
    refresh: () -> Unit,
    openCourse: (String) -> Unit,
) {
    LearningList(if (chooseForAttendance) "选择课程" else "课程列表", courses, refresh) {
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

@Composable
internal fun ChaoxingAttendanceScreen(
    records: LoadState<List<AttendanceEntry>>,
    refresh: () -> Unit,
) {
    LearningList("签到历史", records, refresh) {
        if (records is LoadState.Ready) {
            attendanceItems(records.value, "暂无签到历史")
        } else {
            loadStatus(records, refresh)
        }
    }
}

@Composable
internal fun CourseDetailScreen(
    course: CourseEntry,
    content: LoadState<CourseContent>,
    attendance: Boolean,
    refresh: () -> Unit,
) {
    LearningList(
        title = if (attendance) "签到活动" else "课程内容",
        loadState = content,
        refresh = refresh,
        header = { OutlinedCard(Modifier.fillMaxWidth()) { CourseSummary(course) } },
    ) {
        when (val value = (content as? LoadState.Ready)?.value) {
            is CourseContent.Attendance -> attendanceItems(value.entries, "这门课暂无签到活动")
            is CourseContent.Lessons -> lessonItems(value.entries)
            null -> loadStatus(content, refresh)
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

private fun LazyListScope.attendanceItems(records: List<AttendanceEntry>, emptyMessage: String) {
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
