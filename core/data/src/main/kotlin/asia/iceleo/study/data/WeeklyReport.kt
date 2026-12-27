package asia.iceleo.study.data

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import org.json.JSONObject

fun LocalDate.weekStart(): LocalDate = with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

data class WeeklyCourse(
    val platform: LearningPlatform,
    val name: String,
    val completed: Boolean,
    val progress: String,
    val day: LocalDate,
)

data class DailyDebits(val date: LocalDate, val count: Int, val amount: BigDecimal)

data class WeeklyReport(
    val courses: List<WeeklyCourse>,
    val days: List<DailyDebits>,
    val unidentified: Int,
) {
    val spent: BigDecimal = days.sumOf { it.amount }
    val debits = days.sumOf { it.count.toLong() }
    val completed = courses.count { it.completed }
}

suspend fun StudyApi.weeklyReport(token: String, start: LocalDate): WeeklyReport {
    require(start == start.weekStart())
    return readWeeklyReport(nativeRequest("/points/weekly?start=$start", token = token), start)
}

// Never render an incomplete set of daily totals or a response for a different week as zero.
internal fun readWeeklyReport(payload: Any, start: LocalDate): WeeklyReport {
    fun invalid(): Nothing = throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    fun JSONObject.count(key: String) = text(key)?.toIntOrNull()?.takeIf { it >= 0 } ?: invalid()
    fun JSONObject.label(key: String) = (opt(key) as? String)?.trim()?.takeIf { it.isNotBlank() } ?: invalid()
    val data = payload as? JSONObject ?: invalid()
    if (data.text("start") != start.toString() || data.text("end") != start.plusDays(6).toString()) invalid()
    val daily = data.optJSONArray("days")?.takeIf { it.length() == 7 } ?: invalid()
    val days = List(7) { index ->
        val row = daily.optJSONObject(index) ?: invalid()
        val date = start.plusDays(index.toLong())
        if (row.text("date") != date.toString()) invalid()
        val count = row.count("count")
        val amount = readAmount(row.opt("amount"))
        if (amount.signum() < 0 || amount.scale() > 2 || (count == 0) != (amount.signum() == 0)) invalid()
        DailyDebits(date, count, amount)
    }
    val rows = data.optJSONArray("courses") ?: invalid()
    val courses = List(rows.length()) { index ->
        val row = rows.optJSONObject(index) ?: invalid()
        val platform = LearningPlatform.entries.firstOrNull { it.name == row.text("platform") } ?: invalid()
        val date = days.firstOrNull { it.date.toString() == row.text("date") }?.date ?: invalid()
        WeeklyCourse(platform, row.label("name"), row.opt("completed") as? Boolean ?: invalid(),
            row.label("progress"), date)
    }
    return WeeklyReport(courses, days, data.count("unidentified"))
}
