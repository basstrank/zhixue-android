package asia.iceleo.study.ui

import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import asia.iceleo.study.data.serverInstant
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class TodayAttendance(
    val classes: LoadState<List<AttendanceEntry>>,
    val chats: LoadState<List<AttendanceEntry>>,
    val icve: LoadState<Map<CourseEntry, List<AttendanceEntry>>>,
)

internal data class PendingActivity(val entry: AttendanceEntry, val group: String, val course: CourseEntry? = null)

internal data class TodayOverview(
    val completed: List<DashboardTask>,
    val remaining: List<DashboardTask>,
    val pending: List<PendingActivity>,
    val completionTime: String,
) {
    val courseCount = remaining.sumOf { it.remainingCourses.toLong() }
}

private val activeCourses = setOf(
    DashboardTaskStatus.RUNNING, DashboardTaskStatus.QUEUED, DashboardTaskStatus.PAUSED,
)

internal fun todayOverview(
    tasks: List<DashboardTask>,
    attendance: TodayAttendance,
    now: ZonedDateTime,
    courseDataComplete: Boolean,
): TodayOverview {
    val today = now.toLocalDate()
    val start = today.atStartOfDay(now.zone).toInstant()
    val instant = now.toInstant()
    val completed = tasks.filter { task ->
        task.status == DashboardTaskStatus.COMPLETED &&
            task.completedAt?.let(::serverInstant)?.let { it in start..instant } == true
    }.sortedByDescending { it.completedAt?.let(::serverInstant) }
    val courses = tasks.filter { it.source != DashboardTaskSource.CHAOXING_ATTENDANCE }
    // The dashboard supplies the newest record first. Prefer course identity over a mutable title.
    val seen = mutableSetOf<Pair<DashboardTaskSource, String>>()
    val active = courses.filter { it.status in activeCourses && it.remainingCourses > 0 }
    val remaining = active.filter { task ->
        task.remainingCourses > 1 || task.courseId?.let { seen.add(task.source to it) } != false
    }
    val uncertain = courses.any { it.status == DashboardTaskStatus.UNKNOWN ||
        it.status == DashboardTaskStatus.AWAITING_CONFIRMATION || it.status == DashboardTaskStatus.STOPPING }
    val estimate = if (courseDataComplete && !uncertain) estimatedFinish(active, now) else null
    return TodayOverview(completed, remaining, attendance.pending(now), estimate ?: "暂无法估算")
}

private fun TodayAttendance.pending(now: ZonedDateTime): List<PendingActivity> = buildList {
    val seen = mutableSetOf<Pair<String, String>>()
    fun addActivities(entries: List<AttendanceEntry>, group: String, course: CourseEntry? = null) {
        for (entry in entries) {
            if (entry.status != AttendanceStatus.NOT_SIGNED) continue
            val time = entry.time?.let(::serverInstant)
            if (course == null) {
                // Learning Platform lists live activities. Missing deadlines do not imply expiration.
                if (time != null && time <= now.toInstant()) continue
            } else {
                // ICVE returns historical attendance as well as today's activities.
                val day = time?.atZone(now.zone)?.toLocalDate()?.toString() ?: entry.time?.take(10)?.replace('/', '-')
                if (day != now.toLocalDate().toString() || entry.target == null) continue
            }
            val key = entry.activityKey?.takeUnless { it == entry.time && course == null }
            if (key != null && !seen.add((course?.detailKey ?: "chaoxing") to key)) continue
            add(PendingActivity(entry, group, course))
        }
    }
    addActivities((classes as? LoadState.Ready)?.value.orEmpty(), "学习通 · 课程与班级")
    addActivities((chats as? LoadState.Ready)?.value.orEmpty(), "学习通 · 群聊")
    (icve as? LoadState.Ready)?.value?.forEach { (course, entries) ->
        addActivities(entries, "智慧职教 · ${course.title}", course)
    }
}

private val hourMinute = DateTimeFormatter.ofPattern("HH:mm")
private val dateTime = DateTimeFormatter.ofPattern("M月d日 HH:mm")

private fun estimatedFinish(tasks: List<DashboardTask>, now: ZonedDateTime): String? {
    // Running tasks progress concurrently. The last expected finish determines the overall time.
    val finish = tasks.maxOfOrNull { task ->
        task.estimatedFinish(now.toInstant()) ?: return null
    }?.atZone(now.zone) ?: return null
    return finish.format(if (finish.toLocalDate() == now.toLocalDate()) hourMinute else dateTime)
}

private fun DashboardTask.estimatedFinish(now: Instant): Instant? {
    if (status != DashboardTaskStatus.RUNNING) return null
    val sample = updatedTime ?: return null
    if (sample > now || sample < now.minusSeconds(15 * 60)) return null
    val seconds = estimatedSeconds ?: run {
        val start = startedAt?.let(::serverInstant) ?: return null
        val elapsed = Duration.between(start, sample).seconds
        val fraction = progressFraction?.toDouble() ?: return null
        if (elapsed < 60 || fraction <= 0.0 || fraction >= 1.0) return null
        (elapsed * (1 - fraction) / fraction).toLong()
    }
    if (seconds !in 1..604_800L) return null
    return sample.plusSeconds(seconds).takeIf { it > now }
}
