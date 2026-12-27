package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.LessonEntry
import asia.iceleo.study.data.serverInstant
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val SEARCH_THRESHOLD = 6

@Composable
fun CoursesScreen(
    courses: LoadState<List<CourseEntry>>,
    chooseForAttendance: Boolean,
    refresh: () -> Unit,
    openCourse: (String) -> Unit,
    cachedAtMillis: Long? = null,
    openTasks: (() -> Unit)? = null,
    deadlineLabel: (CourseEntry) -> String? = { null },
) {
    var query by rememberSaveable(chooseForAttendance) { mutableStateOf("") }
    val entries = (courses as? LoadState.Ready)?.value.orEmpty()
    val searchable = entries.size >= SEARCH_THRESHOLD
    val groups = remember(entries, query) {
        val term = query.trim()
        entries.filter { course ->
            !searchable || term.isEmpty() || course.title.contains(term, ignoreCase = true) ||
                course.teacher?.contains(term, ignoreCase = true) == true ||
                course.className?.contains(term, ignoreCase = true) == true
        }.groupBy { it.group }
    }
    LearningList(if (chooseForAttendance) "选择课程" else "课程列表", courses, refresh) {
        if (openTasks != null) item {
            OutlinedButton(onClick = openTasks, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.AutoMirrored.Outlined.List, contentDescription = null, modifier = Modifier.size(20.dp))
                Text("任务记录", Modifier.padding(start = 8.dp))
            }
        }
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
        if (searchable) item {
            LearningSearch("搜索课程、教师或班级", query) { query = it }
        }
        when {
            courses !is LoadState.Ready -> loadStatus(courses, refresh)
            entries.isEmpty() -> item { LearningEmpty("暂无课程") }
            groups.isEmpty() -> item { LearningEmpty("未找到匹配的课程") }
            else -> groups.forEach { (group, members) ->
                if (group != null || groups.size > 1) {
                    item { LearningGroupTitle(group ?: "未分组") }
                }
                items(members) { course ->
                    val key = course.detailKey
                    if (key == null) {
                        Surface(shape = MaterialTheme.shapes.medium) { CourseSummary(course, deadline = deadlineLabel(course)) }
                    } else {
                        Surface(
                            onClick = { openCourse(key) },
                            shape = MaterialTheme.shapes.medium,
                        ) { CourseSummary(course, opensCourse = true, deadline = deadlineLabel(course)) }
                    }
                }
            }
        }
    }
}

private val CourseCacheTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

@Composable
internal fun LearningSearch(label: String, query: String, change: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = query,
        onValueChange = change,
        label = { Text(label) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { change("") }) {
                    Icon(Icons.Outlined.Close, contentDescription = "清空搜索")
                }
            }
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    )
}

@Composable
fun ChaoxingAttendanceScreen(
    records: LoadState<List<AttendanceEntry>>,
    refresh: () -> Unit,
    pending: LoadState<List<AttendanceEntry>> = LoadState.Idle,
    submission: AttendanceSubmission? = null,
    openAttendance: ((AttendanceEntry) -> Unit)? = null,
    blocked: (AttendanceTarget) -> Boolean = { false },
    reconcile: ((AttendanceTarget) -> Unit)? = null,
    pendingTargets: Set<AttendanceTarget> = emptySet(),
) {
    LearningList("待签到活动", if (pending is LoadState.Ready || records is LoadState.Ready) LoadState.Ready(Unit) else pending, refresh) {
        if (submission != null) {
            item { AttendanceFeedback(submission) { reconcile?.invoke(submission.target) } }
        }
        if (pending is LoadState.Ready) {
            attendanceItems(pending.value, "暂无待签到活动", openAttendance, submission, blocked, reconcile, pendingTargets)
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
fun AttendanceActivityScreen(
    title: String,
    activities: LoadState<List<AttendanceEntry>>,
    refresh: () -> Unit,
    submission: AttendanceSubmission?,
    openAttendance: (AttendanceEntry) -> Unit,
    header: (@Composable () -> Unit)? = null,
    blocked: (AttendanceTarget) -> Boolean = { false },
    reconcile: ((AttendanceTarget) -> Unit)? = null,
    pendingTargets: Set<AttendanceTarget> = emptySet(),
) {
    LearningList(title, activities, refresh, header) {
        if (submission != null) {
            item { AttendanceFeedback(submission) { reconcile?.invoke(submission.target) } }
        }
        if (activities is LoadState.Ready) {
            attendanceItems(activities.value, "暂无待签到活动", openAttendance, submission, blocked, reconcile, pendingTargets)
        } else {
            loadStatus(activities, refresh)
        }
    }
}

@Composable
fun ChaoxingAttendanceHistoryScreen(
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
            item {
                StudyHero {
                    Text(
                        "今日 ${todaysRecords.size} 条，成功 $signed 条，失败 $failed 条",
                        Modifier.padding(18.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            attendanceItems(records.value, "暂无签到历史")
        } else {
            loadStatus(records, refresh)
        }
    }
}

@Composable
fun CourseLookupScreen(catalog: LoadState<List<CourseEntry>>, retry: () -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
    ) {
        if (catalog is LoadState.Ready) {
            item { LearningEmpty("课程列表已更新，请返回后重新选择。") }
        } else {
            loadStatus(catalog, retry)
        }
    }
}

@Composable
fun CourseDetailScreen(
    course: CourseEntry,
    content: LoadState<CourseContent>,
    attendance: Boolean,
    refresh: () -> Unit,
    taskControls: (@Composable () -> Unit)? = null,
    attendanceSubmission: AttendanceSubmission? = null,
    openAttendance: ((AttendanceEntry) -> Unit)? = null,
    blocked: (AttendanceTarget) -> Boolean = { false },
    reconcile: ((AttendanceTarget) -> Unit)? = null,
    pendingTargets: Set<AttendanceTarget> = emptySet(),
) {
    var query by rememberSaveable(course.detailKey) { mutableStateOf("") }
    val value = (content as? LoadState.Ready)?.value
    val lessons = (value as? CourseContent.Lessons)?.entries.orEmpty()
    val searchable = lessons.size >= SEARCH_THRESHOLD
    val visibleLessons = remember(lessons, query) {
        val term = query.trim()
        if (!searchable || term.isEmpty()) lessons else lessons.filter {
            it.title.contains(term, ignoreCase = true) || it.section?.contains(term, ignoreCase = true) == true
        }
    }
    LearningList(
        title = if (attendance) "签到活动" else "课程内容",
        loadState = content,
        refresh = refresh,
        header = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StudyHero { CourseSummary(course, featured = true) }
                taskControls?.invoke()
            }
        },
    ) {
        if (attendanceSubmission != null) {
            item { AttendanceFeedback(attendanceSubmission) { reconcile?.invoke(attendanceSubmission.target) } }
        }
        when (value) {
            is CourseContent.Attendance -> attendanceItems(
                value.entries.sortedBy { it.target == null }, "这门课暂无签到活动", openAttendance, attendanceSubmission,
                blocked, reconcile, pendingTargets,
            )
            is CourseContent.Lessons -> {
                if (searchable) item { LearningSearch("搜索章节或课件", query) { query = it } }
                if (visibleLessons.isEmpty()) {
                    item { LearningEmpty(if (lessons.isEmpty()) "暂无章节或课件" else "未找到匹配的章节或课件") }
                } else {
                    lessonItems(visibleLessons)
                }
            }
            null -> loadStatus(content, refresh)
        }
    }
}

@Composable
fun CourseTaskHistoryScreen(
    title: String,
    tasks: LoadState<List<DashboardTask>>,
    refresh: () -> Unit,
    open: (String) -> Unit,
    confirmMissing: (() -> Unit)? = null,
    candidates: Set<String> = emptySet(),
    confirmExisting: ((String) -> Unit)? = null,
    authorize: (() -> Unit)? = null,
) {
    LearningList(title, tasks, refresh) {
        if (tasks is LoadState.Ready) {
            if (confirmExisting != null) {
                item {
                    Text(when {
                        confirmMissing == null -> "同一课程已有任务，请核对编号和时间。任务状态确认前不能重新提交。"
                        candidates.isNotEmpty() -> "找到同一课程的记录，请核对编号和时间。确认后将保留该任务，无需再次提交。"
                        else -> "请核对下方记录。只有确认本次任务未创建，才可返回课程重新提交。"
                    })
                }
            }
            if (tasks.value.isEmpty()) item { LearningEmpty("暂无任务记录") }
            items(tasks.value.sortedByDescending { it.id in candidates }) { task ->
                DashboardTaskCard(task) { task.id?.let(open) }
                val id = task.id
                if (confirmExisting != null && id != null && id in candidates) {
                    Text("任务编号 $id", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { confirmExisting(id) }) { Text("确认是本次任务，返回课程") }
                }
            }
            if (confirmMissing != null) {
                item { OutlinedButton(onClick = confirmMissing) { Text("已核对，本次任务未创建，返回课程") } }
            }
        } else {
            loadStatus(tasks, refresh)
            if (authorize != null) item { OutlinedButton(onClick = authorize) { Text("重新授权") } }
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
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize().imePadding(),
            contentPadding = PaddingValues(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (header != null) item { header() }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SectionTitle(title) }
                    if (loadState is LoadState.Ready) {
                        TextButton(onClick = refresh) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("刷新", Modifier.padding(start = 6.dp))
                        }
                    }
                }
            }
            content()
        }
    }
}

@Composable
private fun LearningEmpty(message: String) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
        Box(Modifier.padding(22.dp), contentAlignment = Alignment.Center) {
            Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun LazyListScope.loadStatus(state: LoadState<*>, retry: () -> Unit) {
    when (state) {
        LoadState.Idle, LoadState.Loading -> repeat(3) { item { SkeletonCard() } }
        is LoadState.Failed -> item {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(state.message, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = retry) { Text("重试") }
                }
            }
        }
        is LoadState.Ready -> Unit
    }
}

@Composable
private fun CourseSummary(
    course: CourseEntry, opensCourse: Boolean = false, featured: Boolean = false, deadline: String? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                course.title,
                style = if (featured) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            )
            val details = listOfNotNull(course.className, course.teacher).distinct().filter { it != course.title }
            if (deadline != null) {
                Text(deadline, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            if (details.isNotEmpty()) {
                Text(
                    details.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (featured) Color.White.copy(alpha = 0.85f)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (opensCourse) {
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private fun LazyListScope.lessonItems(lessons: List<LessonEntry>) {
    var previousSection: String? = null
    lessons.forEach { lesson ->
        val section = lesson.section
        if (section != null && section != previousSection) item { LearningGroupTitle(section) }
        previousSection = section
        item {
            val percent = lesson.progress
            val finished = percent == 100 || lesson.finished == true
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(lesson.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        if (finished) {
                            Icon(
                                Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    val progress = when {
                        percent != null -> "学习进度 $percent%"
                        lesson.finished == true -> "已完成"
                        lesson.finished == false -> "未完成"
                        else -> null
                    }
                    val detail = listOfNotNull(lesson.format, progress).joinToString(" · ")
                    if (detail.isNotEmpty()) LearningDescription(detail)
                    if (percent != null) {
                        StudyProgressBar(
                            progress = percent / 100f,
                            color = if (finished) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                        )
                    }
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
    blocked: (AttendanceTarget) -> Boolean = { false },
    reconcile: ((AttendanceTarget) -> Unit)? = null,
    pendingTargets: Set<AttendanceTarget> = emptySet(),
) {
    if (records.isEmpty()) item { LearningEmpty(emptyMessage) }
    items(records) { record ->
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(record.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    AttendanceBadge(record.status)
                }
                record.type?.takeIf { it != record.title }?.let { LearningDescription(it) }
                record.time?.let { RecordTime(it) }
                val target = record.target
                if (openAttendance != null && record.status == AttendanceStatus.NOT_SIGNED) {
                    if (target != null) {
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = submission?.result != LoadState.Loading && !blocked(target),
                            onClick = { openAttendance(record) },
                        ) { Text("提交签到") }
                        if (target in pendingTargets && reconcile != null) {
                            LearningDescription("上一次提交结果未确认，已暂停重复提交。")
                            OutlinedButton(onClick = { reconcile(target) }, modifier = Modifier.fillMaxWidth()) {
                                Text("已核对记录，允许重新提交")
                            }
                        }
                    } else {
                        LearningDescription("请在对应平台确认活动要求。")
                    }
                }
            }
        }
    }
}

@Composable
private fun AttendanceBadge(status: AttendanceStatus) {
    val colors = MaterialTheme.colorScheme
    val background = when (status) {
        AttendanceStatus.SIGNED -> colors.tertiaryContainer
        AttendanceStatus.FAILED -> colors.errorContainer
        AttendanceStatus.NOT_SIGNED -> colors.primaryContainer
        AttendanceStatus.UNKNOWN -> colors.surfaceVariant
    }
    Surface(color = background, shape = MaterialTheme.shapes.extraSmall) {
        Text(
            status.label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelLarge,
        )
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
