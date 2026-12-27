package asia.iceleo.study.data

import java.math.BigDecimal
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

enum class DashboardTaskSource(
    val title: String,
    val path: String,
    val page: StudyPage,
    val logPath: String? = null,
    val logField: String? = null,
    val statusPath: String? = null,
) {
    CHAOXING("学习通课程", "/course/tasks", StudyPage.CHAOXING_COURSES, "/course/logs", "data", "/course/status"),
    CHAOXING_ATTENDANCE("学习通签到", "/chaoxing/task-list", StudyPage.CHAOXING_ATTENDANCE, "/chaoxing/logs", "data", "/chaoxing/task"),
    ZHIHUISHU("智慧树课程", "/course/zhihuishu/tasks", StudyPage.ZHIHUISHU_COURSES, statusPath = "/course/zhihuishu/tasks"),
    ICVE("智慧职教课程", "/icve/tasks", StudyPage.ICVE_COURSES, "/icve/logs", "logs", "/icve/status"),
}

enum class DashboardTaskStatus(val label: String, val terminal: Boolean = false) {
    RUNNING("进行中"),
    QUEUED("排队中"),
    PAUSED("已暂停"),
    STOPPING("正在结束"),
    FAILED("失败", terminal = true),
    COMPLETED("已完成", terminal = true),
    CANCELLED("已取消", terminal = true),
    AWAITING_CONFIRMATION("执行待核实"),
    UNKNOWN("状态未知"),
}

data class DashboardTask(
    val source: DashboardTaskSource,
    val id: String?,
    val title: String,
    val status: DashboardTaskStatus,
    val updatedAt: String?,
    val progress: String?,
    val statusMessage: String? = null,
    val currentItem: String? = null,
    val videoProgress: DashboardVideoProgress? = null,
    /** 平台课程 id，用于把已完成的任务对应回本地课程名。 */
    val courseId: String? = null,
    val startedAt: String? = null,
    // Never count a creation timestamp as evidence of completion.
    val completedAt: String? = updatedAt,
    val estimatedSeconds: Long? = null,
    val remainingCourses: Int = 1,
    val currentCourse: String? = null,
    val courseIds: Set<String> = emptySet(),
    val failureCode: String? = null,
) {
    fun coversCourse(id: String): Boolean = id == courseId || id in courseIds

    val updatedTime: Instant?
        get() = updatedAt?.let(::serverInstant)
}

data class DashboardVideoProgress(val name: String, val elapsedSeconds: Int, val durationSeconds: Int)

data class DashboardTaskLog(val timestamp: String?, val level: String?, val message: String)

data class DashboardTaskLogPage(val entries: List<DashboardTaskLog>, val cursor: Long)

const val MAX_VISIBLE_TASK_LOGS = 500

private val sensitiveTaskLog = Regex(
    """(?i)\bBearer\s+\S+|(?:token|cookie|password|passwd|secret|authorization|密码|口令|密钥)\s*[:=：]|https?://[^\s]+[?&]|\b[A-Za-z0-9_-]{16,}\.[A-Za-z0-9_-]{16,}\.[A-Za-z0-9_-]{16,}\b""",
)

internal fun readDashboardTaskLogs(
    payload: Any,
    source: DashboardTaskSource,
    requestCursor: Long,
): DashboardTaskLogPage {
    val response = payload as? JSONObject ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    val field = source.logField ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE)
    val rows = response.optJSONArray(field) ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    val nextCursor = response.text("cursor")?.toLongOrNull()
        ?: (requestCursor + rows.length()).coerceAtLeast(requestCursor)
    if (nextCursor < requestCursor || (nextCursor == requestCursor && rows.length() > 0)) {
        throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    }
    val start = (rows.length() - MAX_VISIBLE_TASK_LOGS).coerceAtLeast(0)
    val entries = (start until rows.length()).mapNotNull { index ->
        val row = rows.optJSONObject(index)
        val message = row?.text("message", "msg", "text")
            ?: (rows.opt(index) as? String)?.takeIf(String::isNotBlank)
            ?: return@mapNotNull null
        val timestamp = row?.text("timestamp", "time", "created_at")?.takeIf { serverInstant(it) != null }
        DashboardTaskLog(timestamp, row?.text("level"), taskDisplayText(message))
    }
    return DashboardTaskLogPage(entries, nextCursor)
}

internal fun readDashboardTasks(payload: Any, source: DashboardTaskSource): List<DashboardTask> {
    val items = when (payload) {
        is JSONArray -> payload
        is JSONObject -> payload.optJSONArray("tasks") ?: payload.optJSONObject("data")?.optJSONArray("tasks")
            ?: payload.optJSONArray("data") ?: payload.optJSONArray("result")
            ?: if (source == DashboardTaskSource.CHAOXING_ATTENDANCE) {
                val data = payload.optJSONObject("data")
                listOf("list", "history", "records").firstNotNullOfOrNull { data?.optJSONArray(it) ?: payload.optJSONArray(it) }
            } else null
        else -> null
    } ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)

    val tasks = List(items.length()) { index ->
        val item = items.optJSONObject(index) ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        val progress = item.optJSONObject("progress")
        val status = (item.text("status", "state") ?: progress?.text("status"))?.lowercase()
        val failed = status == "failed" || status == "error"
        val failure = if (failed) item.text("error_message", "failure_reason")
            ?: (item.opt("error") as? String)?.takeIf(String::isNotBlank)
            ?: item.optJSONObject("error")?.text("message") else null
        val message = failure ?: item.text("message") ?: progress?.text("message")
        val updated = item.text("updated_at", "updatedAt")
        val finished = item.text("completed_at", "completedAt", "finished_at", "finishedAt")
        val started = item.text("started_at", "startedAt", "start_time")
        val created = item.text("created_at", "createdAt")
        val courseIds = item.optJSONArray("course_ids")
        val batch = when (source) {
            DashboardTaskSource.ICVE -> progress?.remaining("completed_courses", "total_courses")
            DashboardTaskSource.CHAOXING -> progress?.remaining("completed", "total")
            else -> null
        }
        DashboardTask(
            source = source,
            id = item.text("task_id", "taskId", "id"),
            title = item.text("course_name", "courseName", "name", "title") ?: source.title,
            status = when (status) {
                "running", "started", "processing", "in_progress" -> DashboardTaskStatus.RUNNING
                "queued", "pending", "starting" -> DashboardTaskStatus.QUEUED
                "paused" -> DashboardTaskStatus.PAUSED
                "stopping", "cancelling", "canceling" -> DashboardTaskStatus.STOPPING
                "failed", "error" -> DashboardTaskStatus.FAILED
                "completed", "success", "finished" -> DashboardTaskStatus.COMPLETED
                "cancelled", "canceled" -> DashboardTaskStatus.CANCELLED
                "orphaned" -> DashboardTaskStatus.AWAITING_CONFIRMATION
                else -> if (source == DashboardTaskSource.CHAOXING &&
                    message?.contains("当前节点没有该任务的执行线程") == true
                ) DashboardTaskStatus.AWAITING_CONFIRMATION else DashboardTaskStatus.UNKNOWN
            },
            updatedAt = updated ?: finished ?: started ?: created,
            progress = taskProgress(item, source),
            statusMessage = message?.let(::taskDisplayText),
            failureCode = if (failed) (item.text("error_code", "code") ?: item.optJSONObject("error")?.text("code"))
                ?.takeIf { it.length <= 64 && it.all { ch -> ch.isLetterOrDigit() || ch == '_' } } else null,
            courseIds = if (courseIds == null) emptySet() else (0 until courseIds.length()).mapNotNull {
                courseIds.optString(it).takeIf { id -> id.isNotBlank() && id != "null" }
            }.toSet(),
            currentItem = (item.text("current_video", "currentTask")
                ?: progress?.text("current_video", "currentTask", "current_chapter", "current_course"))?.let(::taskDisplayText),
            videoProgress = if (source == DashboardTaskSource.CHAOXING) progress?.readVideoProgress() else null,
            courseId = item.text("course_id", "courseId") ?: progress?.text("course_id", "courseId")
                ?: courseIds?.takeIf { it.length() == 1 }?.optString(0)?.takeIf { it.isNotBlank() && it != "null" },
            startedAt = started ?: created?.takeIf { source == DashboardTaskSource.ZHIHUISHU },
            completedAt = finished ?: updated,
            estimatedSeconds = (progress?.text("estimated_time", "estimatedTime")
                ?: item.text("estimated_time", "estimatedTime"))?.removeSuffix("s")?.toLongOrNull(),
            remainingCourses = batch ?: courseIds?.length()?.takeIf { it > 0 } ?: 1,
            currentCourse = progress?.text("current_course")?.let(::taskDisplayText),
        )
    }
    val seen = mutableSetOf<String>()
    return tasks.sortedByDescending(DashboardTask::updatedTime).filter { it.id == null || seen.add(it.id) }
}

private fun JSONObject.remaining(doneField: String, totalField: String): Int? {
    val done = text(doneField)?.toIntOrNull() ?: return null
    val total = text(totalField)?.toIntOrNull() ?: return null
    return if (total > 0 && done in 0..total) total - done else null
}

private fun JSONObject.readVideoProgress(): DashboardVideoProgress? {
    val video = optJSONObject("video_progress") ?: return null
    val name = video.text("name")?.let(::taskDisplayText) ?: return null
    val duration = video.text("duration")?.toDoubleOrNull()?.takeIf { it in 1.0..31_536_000.0 } ?: return null
    val elapsed = video.text("current")?.toDoubleOrNull()?.takeIf { it in 0.0..31_536_000.0 } ?: return null
    return DashboardVideoProgress(name, elapsed.coerceAtMost(duration).roundToInt(), duration.roundToInt())
}

private fun taskDisplayText(message: String): String =
    if (sensitiveTaskLog.containsMatchIn(message)) "此条日志包含敏感信息，已隐藏。" else message.take(600)

fun serverInstant(raw: String): Instant? {
    // 智慧树的运行中任务使用带小数的 Unix 秒。
    if (decimalEpoch.matches(raw)) {
        return Instant.ofEpochMilli(raw.toBigDecimal().movePointRight(3).toLong())
    }
    raw.toLongOrNull()?.let { value ->
        return when {
            value <= 0L -> null
            value < 1_000_000_000_000L -> Instant.ofEpochSecond(value)
            else -> Instant.ofEpochMilli(value)
        }
    }
    return try {
        OffsetDateTime.parse(raw).toInstant()
    } catch (_: DateTimeParseException) {
        null
    }
}

private val decimalEpoch = Regex("""[1-9]\d{8,10}\.\d{1,9}""")

private fun taskProgress(item: JSONObject, source: DashboardTaskSource): String? {
    val progress = item.optJSONObject("progress")
    return when (source) {
        DashboardTaskSource.CHAOXING -> progress?.completedOf("completed_chapters", "total_chapters")
            ?: progress?.completedOf("completed", "total")?.let { "课程 $it" }
        DashboardTaskSource.ICVE -> listOfNotNull(
            progress?.completedOf("completed_courses", "total_courses"),
            progress?.text("completed_cells")?.toIntOrNull()?.takeIf { it >= 0 }?.let { "已完成课件 $it" },
        ).joinToString(" · ").takeIf(String::isNotEmpty)
        DashboardTaskSource.ZHIHUISHU -> (progress?.text("percentage") ?: item.text("percentage"))
            ?.toBigDecimalOrNull()?.takeIf { it.scale() in -10..10 && it in BigDecimal.ZERO..Hundred }
            ?.let { "${it.stripTrailingZeros().toPlainString()}%" }
        DashboardTaskSource.CHAOXING_ATTENDANCE -> null
    }
}

private fun JSONObject.completedOf(completedField: String, totalField: String): String? {
    val completed = text(completedField)?.toIntOrNull() ?: return null
    val total = text(totalField)?.toIntOrNull() ?: return null
    return if (total > 0 && completed in 0..total) "$completed/$total" else null
}

private val Hundred = BigDecimal(100)
