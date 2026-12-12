package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.CourseTaskOptions
import asia.iceleo.study.data.LearningPlatform

@Composable
internal fun CourseTaskControls(
    platform: LearningPlatform,
    courseId: String,
    enabled: Boolean,
    receipt: LoadState<String>,
    start: (CourseTaskOptions) -> Unit,
    openTask: (String) -> Unit,
    openTasks: () -> Unit,
    openWallet: () -> Unit,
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
    var speed by remember(preferences) { mutableFloatStateOf(preferences.getFloat("speed", 1f)) }
    var emailNotify by remember(preferences) { mutableStateOf(preferences.getBoolean("email-notify", true)) }
    val busy = receipt == LoadState.Loading
    val failed = receipt as? LoadState.Failed
    val unconfirmed = failed?.problem == ApiProblem.COURSE_TASK_UNCONFIRMED
    var openOnSuccess by rememberSaveable(platform, courseId) { mutableStateOf(false) }
    val scopeSummary = when (platform) {
        LearningPlatform.CHAOXING -> "任务处理视频和文档，可能消耗 R 点。章节测验请在学习通完成。"
        LearningPlatform.ZHIHUISHU -> "学习范围为课程视频。任务可能消耗 R 点。"
        LearningPlatform.ICVE -> "学习范围为视频、文档和图片。任务可能消耗 R 点。"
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

    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("学习配置", style = MaterialTheme.typography.titleMedium)
            if (speeds.isNotEmpty()) {
                Text("播放速度")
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("任务完成邮件", Modifier.weight(1f))
                Switch(checked = emailNotify, enabled = !busy, onCheckedChange = { value ->
                    emailNotify = value
                    preferences.edit { putBoolean("email-notify", value) }
                })
            }
            Text(scopeSummary, style = MaterialTheme.typography.bodySmall)
            Button(enabled = enabled && !busy && !unconfirmed, onClick = {
                openOnSuccess = true
                start(CourseTaskOptions(speed.toDouble(), emailNotify))
            }) { Text(if (busy) "正在创建任务…" else "开始学习任务") }
            if (receipt is LoadState.Ready) {
                OutlinedButton(onClick = { openTask(receipt.value) }) { Text("查看已创建的任务") }
            }
            if (failed != null) {
                Text(failed.message, color = MaterialTheme.colorScheme.error)
                when (failed.problem) {
                    ApiProblem.INSUFFICIENT_POINTS ->
                        OutlinedButton(onClick = openWallet) { Text("打开 R 点钱包") }
                    ApiProblem.COURSE_TASK_UNCONFIRMED, ApiProblem.COURSE_TASK_ACTIVE ->
                        OutlinedButton(onClick = openTasks) { Text("查看任务记录") }
                    else -> Unit
                }
            }
        }
    }
}
