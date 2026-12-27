package asia.iceleo.study.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseTaskOptions
import asia.iceleo.study.data.CourseTaskRange
import asia.iceleo.study.data.LearningPlatform

@Composable
fun CourseTaskControls(
    platform: LearningPlatform,
    courseId: String,
    enabled: Boolean,
    receipt: LoadState<String>,
    start: (CourseTaskOptions) -> Unit,
    openTask: (String) -> Unit,
    openTasks: () -> Unit,
    openWallet: () -> Unit,
    /** Last task the server confirmed for this course, kept even after a failed attempt. */
    confirmedTaskId: String? = null,
    lessons: CourseContent.Lessons? = null,
    active: Boolean = false,
) {
    val context = LocalContext.current
    val preferences = remember(context, platform) {
        context.getSharedPreferences("${platform.name.lowercase(java.util.Locale.ROOT)}-learning-options", 0)
    }
    val speeds = when (platform) {
        LearningPlatform.CHAOXING -> listOf(1f, 1.5f, 2f)
        LearningPlatform.ZHIHUISHU -> listOf(0.5f, 1f, 1.5f, 2f)
        LearningPlatform.ICVE -> emptyList()
    }
    var speed by remember(preferences) {
        mutableFloatStateOf(preferences.getFloat("speed", 1f).takeIf { it in speeds } ?: 1f)
    }
    var emailNotify by remember(preferences) { mutableStateOf(preferences.getBoolean("email-notify", true)) }
    val busy = receipt == LoadState.Loading
    val failed = receipt as? LoadState.Failed
    val unconfirmed = failed?.problem == ApiProblem.COURSE_TASK_UNCONFIRMED
    var openOnSuccess by rememberSaveable(platform, courseId) { mutableStateOf(false) }
    var startId by rememberSaveable(platform, courseId) { mutableStateOf<String?>(null) }
    var endId by rememberSaveable(platform, courseId) { mutableStateOf<String?>(null) }
    val range = CourseTaskRange(startId, endId)
    val validRange = range.isFullCourse || lessons?.allowsRange(range) == true
    val scopeSummary = when (platform) {
        LearningPlatform.CHAOXING -> "任务处理视频和文档，可能消耗 R 点。章节测验请在学习通完成。"
        LearningPlatform.ZHIHUISHU -> "任务处理课程视频，可能消耗 R 点。"
        LearningPlatform.ICVE -> "任务处理视频、文档和图片，可能消耗 R 点。"
    }
    LaunchedEffect(receipt) {
        if (!openOnSuccess) return@LaunchedEffect
        when (receipt) {
            is LoadState.Ready -> {
                openOnSuccess = false
                openTask(receipt.value)
            }
            is LoadState.Failed, LoadState.Idle -> openOnSuccess = false
            else -> Unit
        }
    }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
        Column(
            Modifier.animateContentSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionTitle("学习配置")
            if (lessons != null && (lessons.taskChapters.isNotEmpty() || !range.isFullCourse)) {
                CourseRangePicker(
                    chapters = lessons.taskChapters,
                    range = range,
                    valid = validRange,
                    enabled = enabled && !busy,
                    onChange = {
                        startId = it.startChapterId
                        endId = it.endChapterId
                    },
                )
            }
            if (speeds.isNotEmpty()) {
                Text("播放速度", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    speeds.forEach { value ->
                        FilterChip(
                            selected = speed == value,
                            enabled = !busy,
                            onClick = {
                                speed = value
                                preferences.edit { putFloat("speed", value) }
                            },
                            label = { Text("${value}×") },
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                    value = emailNotify,
                    enabled = !busy,
                    role = Role.Switch,
                    onValueChange = { value ->
                        emailNotify = value
                        preferences.edit { putBoolean("email-notify", value) }
                    },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("任务完成邮件", Modifier.weight(1f))
                Switch(checked = emailNotify, enabled = !busy, onCheckedChange = null)
            }
            Text(scopeSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(
                enabled = enabled && validRange && !busy && !unconfirmed && !active,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                onClick = {
                    openOnSuccess = true
                    start(CourseTaskOptions(speed.toDouble(), emailNotify, range))
                },
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                }
                Text(if (busy) "正在创建任务…" else "开始学习任务", Modifier.padding(start = 6.dp))
            }
            val openable = (receipt as? LoadState.Ready)?.value ?: confirmedTaskId
            if (active && !unconfirmed && failed?.problem != ApiProblem.COURSE_TASK_ACTIVE) {
                Text("已有任务尚未结束，请先核对最新状态。", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = openTasks, modifier = Modifier.fillMaxWidth()) { Text("查看任务记录") }
            }
            if (openable != null) {
                OutlinedButton(onClick = { openTask(openable) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (receipt is LoadState.Ready) "查看已创建的任务" else "打开上次创建的任务")
                }
            }
            if (failed != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(failed.message, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
                when (failed.problem) {
                    ApiProblem.INSUFFICIENT_POINTS ->
                        OutlinedButton(onClick = openWallet, modifier = Modifier.fillMaxWidth()) { Text("打开 R 点钱包") }
                    ApiProblem.COURSE_TASK_UNCONFIRMED, ApiProblem.COURSE_TASK_ACTIVE ->
                        OutlinedButton(onClick = openTasks, modifier = Modifier.fillMaxWidth()) { Text("查看任务记录") }
                    else -> Unit
                }
            }
        }
    }
}
