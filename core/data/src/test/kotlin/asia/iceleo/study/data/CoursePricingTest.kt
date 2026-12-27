package asia.iceleo.study.data

import asia.iceleo.study.data.LearningPlatform.CHAOXING
import asia.iceleo.study.data.LearningPlatform.ICVE
import asia.iceleo.study.data.LearningPlatform.ZHIHUISHU
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoursePricingTest {
    private val rules = JSONObject("""{
        "price_tiers":[{"max_jobs":5,"price":"2.15"},{"max_jobs":9,"price":"3"},{"max_jobs":null,"price":"4.5"}],
        "icve_chapter_price":"0.15"
    }""")

    private fun lessons(platform: LearningPlatform, payload: String) =
        CourseContent.Lessons(readLessons(JSONObject(payload), platform))

    @Test fun chapterPricesUseInclusiveTiersAndOriginalOrderBeforeSkippingCompletedChapters() {
        val data = lessons(CHAOXING, """{"chapters":[
            {"id":"10","jobCount":"5","has_finished":false},
            {"id":"2","jobCount":6,"has_finished":true},
            {"id":"3","jobCount":9,"has_finished":false},
            {"id":"4","jobCount":0,"has_finished":false},
            {"id":"5","jobCount":10,"has_finished":false}
        ]}""")
        val prices = readCoursePricing(rules, CHAOXING)
        fun cost(start: String? = null, end: String? = null) =
            prices.estimate(data, CourseTaskRange(start, end))?.cost?.toPlainString()
        assertEquals("9.65", cost())
        assertEquals("7.5", cost("2"))
        assertEquals("5.15", cost(end = "3"))
        assertEquals("3", cost("2", "4"))
        assertEquals("0", cost("2", "2"))
        assertEquals("0", cost("4", "4"))
        assertNull(cost("3", "10"))
        assertNull(cost(end = "gone"))
    }

    @Test fun unknownJobsCannotShowFreeAndDoNotAffectAnotherRange() {
        val data = lessons(CHAOXING, """{"chapters":[
            {"id":"a","jobCount":"?"},{"id":"b","jobCount":6},{"id":"c","jobCount":-1}
        ]}""")
        val prices = readCoursePricing(rules, CHAOXING)
        assertNull(prices.estimate(data, CourseTaskRange()))
        assertNull(prices.estimate(data, CourseTaskRange("c")))
        assertNull(prices.estimate(CourseContent.Lessons(emptyList()), CourseTaskRange()))
        val middle = requireNotNull(prices.estimate(data, CourseTaskRange("b","b")))
        assertEquals("3", middle.cost.toPlainString())
        assertTrue(middle.assumedUnfinished)
    }

    @Test fun zhihuishuCountsDistinctUnfinishedVideosWithinBothBoundaryChapters() {
        val entries = readZhihuishuVideos(JSONObject("""{"videos":[
            {"chapter_id":"a","id":"v1","status":"completed"},
            {"chapter_id":"a","id":"v2","status":"pending"},
            {"chapter_id":"b","id":"v3","status":"pending"},
            {"chapter_id":"b","id":"v3","status":"pending"},
            {"chapter_id":"b","id":"v4","watch_state":1},
            {"chapter_id":"b","id":"v5","status":"pending"},
            {"chapter_id":"c","id":"v6","status":"pending"}
        ]}"""))
        val prices = readCoursePricing(rules, ZHIHUISHU)
        val result = prices.estimate(CourseContent.Lessons(entries), CourseTaskRange("a", "b"))
        assertEquals("6.45", result?.cost?.toPlainString())
        assertEquals(3, result?.units)
    }

    @Test fun zhihuishuNestedVideosRespectWatchStateAndChapterOnlyDetailsDoNotQuote() {
        val prices = readCoursePricing(rules, ZHIHUISHU)
        val data = lessons(ZHIHUISHU, """{"chapters":[{"chapterId":"1","videos":[
            {"id":"1","watchState":1},{"id":"2","watchState":0},{"id":"3","status":"completed"}
        ]}]}""")
        assertEquals("2.15", prices.estimate(data, CourseTaskRange())?.cost?.toPlainString())
        val unknown = lessons(ZHIHUISHU, """{"chapters":[{"chapterId":"1","title":"绪论"}]}""")
        assertNull(prices.estimate(unknown, CourseTaskRange()))
    }

    @Test fun icveChargesOncePerUnfinishedEligibleCellUsingExactDecimalAmounts() {
        val data = lessons(ICVE, """{"leaves":[
            {"id":"a","fileType":"PDF","_speed":100},
            {"id":"b","fileType":"PDF","_speed":99.9},
            {"id":"c","fileType":"img","_speed":0},
            {"id":"c","fileType":"img","_speed":0},
            {"id":"d","fileType":"测验","_speed":30},
            {"id":"e","fileType":"homework","_speed":0},
            {"id":"f","fileType":"压缩包","_speed":0}
        ]}""")
        val prices = readCoursePricing(rules, ICVE)
        val range = CourseTaskRange("a", "e")
        assertEquals("0.30", prices.estimate(data, CourseTaskRange(), "SPOC")?.cost?.toPlainString())
        assertEquals("0.45", prices.estimate(data, range, "RESOURCE")?.cost?.toPlainString())
        assertEquals("0.15", prices.estimate(data, CourseTaskRange("b","b"))?.cost?.toPlainString())
    }

    @Test fun malformedOrIncompleteRulesNeverImplyFreePricing() {
        for (tiers in listOf(
            "[]", """[{"max_jobs":4,"price":2}]""", """[{"max_jobs":null,"price":-1}]""",
            """[{"max_jobs":null,"price":"bad"}]""", """[{"price":"2"}]""",
            """[{"max_jobs":3,"price":1},{"max_jobs":2,"price":2},{"max_jobs":null,"price":3}]""",
        )) {
            val error = assertThrows(StudyApiException::class.java) {
                readCoursePricing(JSONObject("""{"price_tiers":$tiers}"""), CHAOXING)
            }
            assertEquals(ApiProblem.INVALID_RESPONSE, error.problem)
        }
        assertThrows(StudyApiException::class.java) { readCoursePricing(JSONObject(), ICVE) }
    }
}
