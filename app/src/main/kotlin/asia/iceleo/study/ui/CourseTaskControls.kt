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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import asia.iceleo.study.data.StudyApiException
import kotlinx.coroutines.launch

@Composable
internal fun CourseTaskControls(
    platform: LearningPlatform,
    courseId: String,
    enabled: Boolean,
    start: suspend (CourseTaskOptions) -> String,
    openTask: (String) -> Unit,
    onSessionExpired: () -> Unit,
    onPlatformExpired: () -> Unit,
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
    var busy by remember(platform, courseId) { mutableStateOf(false) }
    var submitted by rememberSaveable(platform, courseId) { mutableStateOf(false) }
    var notice by rememberSaveable(platform, courseId) { mutableStateOf<String?>(null) }
    val scopeSummary = when (platform) {
        LearningPlatform.CHAOXING -> "任务处理视频和文档，章节测验请在学习通完成。"
        LearningPlatform.ZHIHUISHU -> "学习范围为课程视频。任务可能消耗 R 点。"
        LearningPlatform.ICVE -> "学习范围为视频、文档和图片。任务可能消耗 R 点。"
    }
    val scope = rememberCoroutineScope()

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
            Button(enabled = enabled && !busy && !submitted, onClick = {
                if (busy || submitted) return@Button
                busy = true
                notice = null
                scope.launch {
                    try {
                        val taskId = start(CourseTaskOptions(speed.toDouble(), emailNotify))
                        openTask(taskId)
                    } catch (error: StudyApiException) {
                        when {
                            error.problem == ApiProblem.SESSION_EXPIRED -> onSessionExpired()
                            error.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED -> onPlatformExpired()
                            error.httpStatus == 409 -> notice = "已有任务在运行，请返回任务记录查看。"
                            error.problem in setOf(ApiProblem.NETWORK, ApiProblem.SERVER, ApiProblem.INVALID_RESPONSE) -> {
                                submitted = true
                                notice = "暂未确认任务是否创建，请先返回任务记录核对。"
                            }
                            else -> notice = error.problem.message
                        }
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (busy) "正在创建任务…" else "开始学习任务") }
            notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
