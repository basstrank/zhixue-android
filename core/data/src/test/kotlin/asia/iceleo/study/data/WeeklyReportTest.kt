package asia.iceleo.study.data

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WeeklyReportTest {
    private val start = LocalDate.of(2026, 12, 28)

    private fun data() = JSONObject().put("start", start.toString()).put("end", "2027-01-03")
        .put("unidentified", 1)
        .put("courses", JSONArray("""[{"date":"2026-12-29","platform":"ICVE","name":"数学",
            "completed":true,"progress":"已完成"}]"""))
        .put("days", JSONArray().apply {
            repeat(7) {
                put(JSONObject().put("date", start.plusDays(it.toLong()).toString())
                    .put("count", listOf(501, 1).getOrNull(it) ?: 0)
                    .put("amount", listOf("50.10", "0.20").getOrNull(it) ?: "0"))
            }
        })

    @Test fun mondayWeekCrossesYear() {
        assertEquals(start, start.weekStart())
        assertEquals(start, LocalDate.of(2027, 1, 3).weekStart())
        assertEquals(start.plusWeeks(1), LocalDate.of(2027, 1, 4).weekStart())
    }

    @Test fun authenticatedGetAggregatesBeyondWalletPageWithoutRounding() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(data().toString()))
            val api = StudyApi(server.url("/api/v1").toString())
            val report = runBlocking { api.weeklyReport("fixture", start) }
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/v1/points/weekly?start=2026-12-28", request.path)
            assertEquals("Bearer fixture", request.getHeader("Authorization"))
            assertEquals("50.3", report.spent.toPlainString())
            assertEquals(502L, report.debits)
            assertEquals(1, report.unidentified)
            assertEquals(1, report.completed)
            assertEquals("数学", report.courses.single().name)
        }
    }

    @Test fun misdatedMissingOrInvalidRowsNeverBecomeFalseZero() {
        fun rejected(edit: (JSONObject) -> Unit) {
            val error = assertThrows(StudyApiException::class.java) { readWeeklyReport(data().apply(edit), start) }
            assertEquals(ApiProblem.INVALID_RESPONSE, error.problem)
        }
        rejected { it.put("end", "2027-01-04") }
        rejected { it.getJSONArray("days").remove(5) }
        rejected { it.getJSONArray("days").getJSONObject(6).put("date", start.toString()) }
        rejected { it.getJSONArray("days").getJSONObject(1).put("amount", "-0.2") }
        rejected { it.getJSONArray("days").getJSONObject(0).put("count", 0) }
        rejected { it.getJSONArray("courses").getJSONObject(0).put("completed", "false") }
        rejected { it.remove("courses") }
    }

    @Test fun expiredSessionAndLoadingFailureAreDistinct() {
        MockWebServer().use { server ->
            val api = StudyApi(server.url("/api/v1").toString())
            for ((code, problem) in listOf(401 to ApiProblem.SESSION_EXPIRED, 503 to ApiProblem.SERVER)) {
                server.enqueue(MockResponse().setResponseCode(code).setBody("{}"))
                val error = assertThrows(StudyApiException::class.java) {
                    runBlocking { api.weeklyReport("fixture", start) }
                }
                assertEquals(problem, error.problem)
            }
        }
    }
}
