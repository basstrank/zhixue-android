package asia.iceleo.study.data

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class TodayTaskParsingTest {
    private fun parse(json: String, source: DashboardTaskSource = DashboardTaskSource.CHAOXING) =
        readDashboardTasks(JSONArray("[$json]"), source).single()

    @Test fun failureReasonsUseSanitizedServerEvidence() {
        assertEquals("登录失效", parse("""{"status":"failed","error_message":"登录失效"}""").statusMessage)
        assertEquals("请求超时", parse("""{"status":"error","error":"请求超时"}""").statusMessage)
        assertEquals("此条日志包含敏感信息，已隐藏。",
            parse("""{"status":"failed","error":"cookie=private"}""").statusMessage)
        assertNull(parse("""{"status":"completed","error":"历史错误"}""").statusMessage)
    }

    @Test fun explicitCompletionWinsAndCreationIsNotCompletion() {
        val task = parse("""{"status":"completed","created_at":1,"updated_at":3,"finished_at":2}""")
        assertEquals("2", task.completedAt)
        assertEquals("3", task.updatedAt)
        assertNull(parse("""{"status":"completed","created_at":1}""").completedAt)
        assertNull(parse("""{"status":"completed","started_at":1}""").completedAt)
    }

    @Test fun fractionalEpochAndServerEstimateArePreserved() {
        val task = parse("""{"status":"running","created_at":1700000000,"updated_at":1700001200.125,
            "percentage":42,"estimated_time":"200s"}""", DashboardTaskSource.ZHIHUISHU)
        assertEquals(Instant.ofEpochMilli(1700001200125L), task.updatedTime)
        assertEquals(200L, task.estimatedSeconds)
        assertEquals("1700000000", task.startedAt)
        assertNull(serverInstant("1000.2"))
        assertNull(serverInstant("12月25日"))
    }

    @Test fun closedChatActivitiesAreNotPending() {
        val records = readChaoxingChatAttendance(JSONArray("""[
            {"activeId":"1","status":"signed"},{"activeId":"2","status":"expired"},
            {"activeId":"3","status":"active","deadline":"2026-12-27T08:00:00Z"}]"""))
        assertEquals("3", records.single().activityKey)
        assertEquals("2026-12-27T08:00:00Z", records.single().time)
    }

    @Test fun batchCoursesAreNotChaptersOrCells() {
        val task = parse("""{"course_ids":["abc"],"progress":{"completed_chapters":2,"total_chapters":10}}""")
        assertEquals("abc", task.courseId)
        assertEquals(1, task.remainingCourses)
        assertEquals(3, parse("""{"progress":{"completed":2,"total":5}}""").remainingCourses)
        assertEquals(4, parse("""{"progress":{"total_courses":6,"completed_courses":2,"completed_cells":40}}""",
            DashboardTaskSource.ICVE).remainingCourses)
        assertEquals(1, parse("""{"progress":{"total_courses":5,"completed_courses":9}}""",
            DashboardTaskSource.ICVE).remainingCourses)
    }
}
