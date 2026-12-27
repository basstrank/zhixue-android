package asia.iceleo.study.data

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import org.json.JSONObject

val courseZone: ZoneId = ZoneId.of("Asia/Shanghai")

private val dateFields = listOf(
    "courseDeadline", "course_deadline", "deadline", "dueDate", "due_date", "dueAt", "due_at",
    "studyEndTime", "study_end_time", "learnEndTime", "learningEndTime", "studyEndDate",
    "courseEndTime", "course_end_time", "courseEndDate", "course_end_date", "classEndTime",
    "endDate", "end_date", "endTime", "end_time", "endAt", "end_at",
)
private val unixTime = Regex("""\d{10}(?:\.\d{1,9})?|\d{13}""")
private val compactDate = Regex("""\d{8}""")

// Date-only fields use the platform calendar, while timestamps must be converted before truncation.
internal fun parseCourseDate(raw: String): LocalDate? {
    val text = raw.trim().replace('/', '-').replace(' ', 'T')
    return try {
        when {
            compactDate.matches(text) -> LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE)
            unixTime.matches(text) -> serverInstant(text)?.atZone(courseZone)?.toLocalDate()
            text.length == 10 -> LocalDate.parse(text)
            'T' in text -> serverInstant(text)?.atZone(courseZone)?.toLocalDate()
                ?: LocalDateTime.parse(text).toLocalDate()
            else -> null
        }?.takeIf { it.year in 2000..2199 }
    } catch (_: DateTimeException) {
        null
    }
}

internal fun JSONObject.courseDeadline(): LocalDate? =
    dateFields.firstNotNullOfOrNull { text(it)?.let(::parseCourseDate) }

internal fun JSONObject.courseCompleted(): Boolean? {
    val flag = text("courseCompleted", "isCompleted", "is_completed", "isFinished", "is_finished",
        "hasFinished", "has_finished", "completed", "finished")
    when (flag?.lowercase()) {
        "1", "true" -> return true
        "0", "false" -> return false
    }
    when (text("studyStatus", "learnStatus", "completionStatus", "status")?.lowercase()) {
        "completed", "finished", "已完成", "已学完" -> return true
        "studying", "learning", "in_progress", "学习中" -> return false
    }
    val progress = text("courseProgress", "learnProgress", "studyProgress", "progress", "percentage", "_speed")
        ?.removeSuffix("%")?.trim()?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }
    // A bare 1 can mean either 1% or a fraction. It is not proof of completion.
    return progress?.let { it == 100.0 }
}

fun List<LessonEntry>.allLessonsFinished(): Boolean? = when {
    isEmpty() -> null
    all { it.finished == true || it.progress == 100 } -> true
    any { it.finished == false || (it.progress != null && it.progress < 100) } -> false
    else -> null
}

fun LocalDate.deadlineLabel(today: LocalDate, completed: Boolean): String {
    val days = ChronoUnit.DAYS.between(today, this)
    val label = when {
        completed -> "已完成"
        days < 0 -> "已截止"
        days == 0L -> "今天截止"
        else -> "剩余 $days 天"
    }
    return "截止日期 $this · $label"
}
