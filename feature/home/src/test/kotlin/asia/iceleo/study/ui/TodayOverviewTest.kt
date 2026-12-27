package asia.iceleo.study.ui

import asia.iceleo.study.data.*
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class TodayOverviewTest {
    private val now = ZonedDateTime.parse("2026-12-27T00:10:00+08:00[Asia/Shanghai]")
    private val task = DashboardTask(DashboardTaskSource.CHAOXING, "t1", "数学", DashboardTaskStatus.RUNNING,
        now.toInstant().toString(), "1/4", courseId = "42", startedAt = now.minusMinutes(10).toInstant().toString())
    private val empty = TodayAttendance(LoadState.Ready(emptyList()), LoadState.Ready(emptyList()), LoadState.Idle)
    private fun overview(vararg items: DashboardTask) = todayOverview(items.toList(), empty, now, true)

    private val emptyGroups = DashboardTaskSource.entries.associateWith {
        LoadState.Ready(emptyList<DashboardTask>())
    }

    @Test fun widgetUsesDashboardCountsAndNeverExposesNames() {
        val done = task.copy(status = DashboardTaskStatus.COMPLETED)
        val groups = emptyGroups + (task.source to LoadState.Ready(listOf(task, task.copy(id = "2"), done)))
        assertEquals(TodaySummary("1", "1", "0", "00:40", false), todaySummary(groups, empty, now))
        assertEquals(TodaySummary("0", "1", "0", null, false), todaySummary(groups, empty, now.plusDays(1)))
    }

    @Test fun widgetShowsLowerBoundsOnlyForIncompleteMetrics() {
        val groups = emptyGroups - DashboardTaskSource.CHAOXING_ATTENDANCE +
            (task.source to LoadState.Ready(listOf(task, task.copy(status = DashboardTaskStatus.COMPLETED))))
        assertEquals(TodaySummary("1+", "1", "0", "00:40", true), todaySummary(groups, empty, now))
        assertEquals(TodaySummary("—", "—", "—", null, true),
            todaySummary(emptyMap(), empty.copy(classes = LoadState.Loading), now))
    }

    @Test fun widgetDistinguishesZeroFromPartialAttendance() {
        val entry = AttendanceEntry("隐私", null, AttendanceStatus.NOT_SIGNED, activityKey = "a")
        val signs = empty.copy(classes = LoadState.Ready(listOf(entry)), chats = LoadState.Failed("离线"))
        assertEquals(TodaySummary("0", "0", "1+", null, true), todaySummary(emptyGroups, signs, now))
        assertEquals(TodaySummary("0", "0", "0", null, false), todaySummary(emptyGroups, empty, now))
    }

    @Test fun deviceDayExcludesOldMissingAndFutureTimes() {
        val done = task.copy(status = DashboardTaskStatus.COMPLETED, completedAt = "2026-12-26T16:00:00Z")
        val tasks = listOf(done, done.copy(id = "2", completedAt = "2026-12-26T15:59:59Z"),
            done.copy(id = "3", completedAt = null), done.copy(id = "4", completedAt = "bad"),
            done.copy(id = "5", completedAt = now.plusMinutes(5).toInstant().toString()), task)
        assertEquals(listOf(done), todayOverview(tasks, empty, now, true).completed)
        assertEquals(0, todayOverview(tasks, empty, now.plusDays(1), true).completed.size)
    }

    @Test fun courseIdentityIncludesPlatformAndPreservesDistinctTasksWithoutCourseIds() {
        val board = overview(task, task.copy(id = "repeat"), task.copy(source = DashboardTaskSource.ICVE),
            task.copy(id = "batch", courseId = null, remainingCourses = 4),
            task.copy(id = "no-id", courseId = null, status = DashboardTaskStatus.PAUSED),
            task.copy(source = DashboardTaskSource.CHAOXING_ATTENDANCE, courseId = null),
            task.copy(id = "failed", courseId = null, status = DashboardTaskStatus.FAILED))
        assertEquals(7L, board.courseCount)
        assertEquals(4, board.remaining.size)
        assertEquals("暂无法估算", board.completionTime)
    }

    @Test fun lastParallelFinishIncludesDateAcrossMidnight() {
        assertEquals("00:40", overview(task).completionTime)
        assertEquals("01:10", overview(task, task.copy(courseId = "2", estimatedSeconds = 3600L)).completionTime)
        assertEquals("12月28日 00:10", overview(task.copy(estimatedSeconds = 86400L)).completionTime)
    }

    @Test fun incompleteStaleInvalidOrQueuedWorkHasNoEstimate() {
        val missing = "暂无法估算"
        assertEquals(missing, todayOverview(listOf(task), empty, now, false).completionTime)
        assertEquals(missing, overview().completionTime)
        for (other in listOf(task.copy(progress = "0/5"), task.copy(progress = "100%"),
            task.copy(status = DashboardTaskStatus.QUEUED), task.copy(startedAt = null),
            task.copy(estimatedSeconds = Long.MAX_VALUE), task.copy(updatedAt = "2026-12-25T10:00:00Z"),
            task.copy(updatedAt = "bad"), task.copy(status = DashboardTaskStatus.AWAITING_CONFIRMATION))) {
            assertEquals(missing, overview(task, other.copy(courseId = "other")).completionTime)
        }
    }

    @Test fun onlyLiveUnsignedActivitiesRemainAndSharedIdsCountOnce() {
        val activity = AttendanceEntry("课堂", "2026-12-27T01:00:00+08:00", AttendanceStatus.NOT_SIGNED,
            activityKey = "a")
        val icve = activity.copy(time = "2026-12-27", target = AttendanceTarget.Icve("a"))
        val attendance = TodayAttendance(
            LoadState.Ready(listOf(activity, activity.copy(activityKey = "b", time = "2026-12-26T15:00:00Z"),
                activity.copy(activityKey = "c", status = AttendanceStatus.SIGNED))),
            LoadState.Ready(listOf(activity, activity.copy(title = "群聊", time = null, activityKey = "d"))),
            LoadState.Ready(mapOf(CourseEntry("外语", "language") to listOf(icve,
                icve.copy(time = "2026-12-26", activityKey = "e"), icve.copy(target = null, activityKey = "f")))),
        )
        val pending = todayOverview(emptyList(), attendance, now, true).pending
        assertEquals(listOf("课堂", "群聊", "课堂"), pending.map { it.entry.title })
        assertEquals("外语", pending.last().course?.title)
    }
}
