package asia.iceleo.study.data

import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CourseDeadlinesTest {
    private val end = LocalDate.of(2028, 3, 1)

    @Test fun datesUseChinaCalendarAndHandleOffsetsAndBothEpochUnits() {
        val instant = end.atStartOfDay(courseZone).toInstant()
        listOf("2028-03-01", "20280301", "2028/03/01 23:59:59", "2028-02-29T16:00:00Z",
            "2028-03-01T08:00:00+08:00", instant.epochSecond.toString(), instant.toEpochMilli().toString(),
        ).forEach { assertEquals(it, end, parseCourseDate(it)) }
        assertEquals(end.minusDays(1), parseCourseDate("2028-02-29T15:59:59.999Z"))
    }

    @Test fun invalidDatesAndUnrelatedTimesAreNeverDeadlines() {
        listOf("2023-02-29", "0", "-1", "2027-02-29 25:61", "2028-03-01extra", "999999999999999999",
            "0000-00-00", "今天", "2028-12-01T25:00").forEach { assertNull(it, parseCourseDate(it)) }
        assertNull(JSONObject("""{"startTime":"2028-03-01","updated_at":"2028-03-02"}""").courseDeadline())
    }

    @Test fun allCatalogShapesCarryDateAndCompletion() {
        val flat = JSONObject("""{"courses":[{"id":"1","deadline":"2028-03-01","has_finished":1}]}""")
        val grouped = JSONObject("""{"data":{"groups":[{"courses":[{"courseId":1,"studyEndTime":"2028-03-01","progress":"100%"}]}]}}""")
        val icve = JSONObject("""{"data":[{"courseId":1,"endTime":"2028-03-01 14:00:00","isCompleted":true}]}""")
        listOf(readCourses(flat, LearningPlatform.CHAOXING),
            readCourses(grouped, LearningPlatform.ZHIHUISHU, true),
            readCourses(icve, LearningPlatform.ICVE)).forEach {
            assertEquals(end, it.single().deadline)
            assertEquals(true, it.single().completed)
        }
    }

    @Test fun onlyPositiveEvidenceCompletesACourse() {
        assertNull(JSONObject("""{"status":"ended"}""").courseCompleted())
        assertEquals(false, JSONObject("""{"progress":"99.99%"}""").courseCompleted())
        assertEquals(false, JSONObject("""{"progress":1}""").courseCompleted())
        assertEquals(false, JSONObject("""{"completed":false,"progress":100}""").courseCompleted())
        assertNull(emptyList<LessonEntry>().allLessonsFinished())
        assertNull(listOf(LessonEntry("未知")).allLessonsFinished())
        assertEquals(true, listOf(LessonEntry("甲", finished = true), LessonEntry("乙", progress = 100)).allLessonsFinished())
        val lessons = readLessons(JSONObject("""{"leaves":[{"_speed":99.99}]}"""), LearningPlatform.ICVE)
        assertEquals(false, lessons.allLessonsFinished())
    }

    @Test fun daysUseCalendarBoundariesAndNeverShowNegativeCountdowns() {
        assertEquals("截止日期 2028-03-01 · 剩余 7 天", end.deadlineLabel(end.minusDays(7), false))
        assertTrue(end.deadlineLabel(end.minusDays(1), false).endsWith("剩余 1 天"))
        assertTrue(end.deadlineLabel(end, false).endsWith("今天截止"))
        assertTrue(end.deadlineLabel(end.plusDays(1), false).endsWith("已截止"))
        assertTrue(end.deadlineLabel(end.minusDays(3), true).endsWith("已完成"))
    }
}
