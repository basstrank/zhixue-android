package asia.iceleo.study.data

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class StudyApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: StudyApi

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
        api = StudyApi(server.url("/api/v1").toString())
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    @Test
    fun sendsEmailAndPasswordAsJsonAndReadsAccessToken() = runBlocking {
        respond(200, """{"access_token":"test-session","shuake_token":"platform-only"}""")

        val session = api.signIn("dev@example.com", "dummy-password")
        assertEquals("test-session", session.accessToken)
        assertEquals("platform-only", session.platformToken)
        val request = recordedRequest()
        val body = JSONObject(request.body.readUtf8())
        assertEquals("/api/v1/auth/login", request.path)
        assertEquals("POST", request.method)
        assertEquals("application/json; charset=utf-8", request.getHeader("Content-Type"))
        assertNull(request.getHeader("Authorization"))
        assertEquals("dev@example.com", body.getString("email"))
        assertEquals("dummy-password", body.getString("password"))
    }

    @Test
    fun acceptsOlderTokenField() = runBlocking {
        respond(200, """{"token":"older-token"}""")
        val session = api.signIn("dev@example.com", "dummy-password")
        assertEquals("older-token", session.accessToken)
        assertNull(session.platformToken)
    }

    @Test
    fun rejectsPlatformOnlyToken() {
        respond(200, """{"shuake_token":"platform-only"}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) {
            api.signIn("dev@example.com", "dummy-password")
        }
    }

    @Test
    fun loadsActualBalanceWithBearerHeaderAndFormatsPlainDecimal() = runBlocking {
        respond(200, """{"balance":"120.00"}""")

        assertEquals("120", api.balance("test-session"))
        val request = recordedRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/points/balance", request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
    }

    @Test
    fun differentiatesExpiredSessionAndInvalidCredentials() {
        respond(401, """{"code":"AUTH_TOKEN_EXPIRED"}""")
        respond(401, """{"detail":"invalid"}""")

        assertProblem(ApiProblem.SESSION_EXPIRED) { api.balance("old-session") }
        assertProblem(ApiProblem.INVALID_CREDENTIALS) {
            api.signIn("dev@example.com", "bad-password")
        }
    }

    @Test
    fun malformedExtremeBalanceReturnsAnApiError() {
        respond(200, """{"balance":"100e2147483647"}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { api.balance("test-session") }
    }

    @Test
    fun recognizesAnExpiredSessionEvenWithAnOversizedErrorBody() {
        respond(401, "x".repeat(2_100_000))
        assertProblem(ApiProblem.SESSION_EXPIRED) { api.balance("old-session") }
    }

    @Test
    fun recognizesTheServerExpiryCodeOnAForbiddenResponse() {
        respond(403, """{"code":"AUTH_TOKEN_EXPIRED"}""")
        assertProblem(ApiProblem.SESSION_EXPIRED) { api.balance("old-session") }
    }

    @Test
    fun readsLedgerAmountsAndUsesTheExistingSession() = runBlocking {
        respond(200, """{"items":[{"kind":"consume_point","amount":"-1.25","balance_after":18.75,"created_at":"2026-01-02T12:00:00+08:00"}]}""")
        val ledger = api.pointsLedger("test-session").single()
        assertEquals("consume_point", ledger.kind)
        assertEquals("-1.25", ledger.change.toPlainString())
        assertEquals("18.75", ledger.balanceAfter?.toPlainString())
        assertEquals("2026-01-02T12:00:00+08:00", ledger.createdAt)
        val request = recordedRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/points/ledger?limit=50", request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
    }

    @Test
    fun rechargeRecordsRespectServerStatusAndAllowUnknownCreditedAmount() = runBlocking {
        respond(200, """{"items":[{"order_no":"demo-order","amount_yuan":2.5,"status":"pending","total_points":null}]}""")
        val order = api.rechargeOrders("test-session").single()
        assertEquals("demo-order", order.number)
        assertEquals("pending", order.status)
        assertEquals("2.5", order.amountYuan.toPlainString())
        assertNull(order.totalPoints)
        val request = recordedRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/points/orders?limit=10", request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
    }

    @Test
    fun bothWalletHistoriesDistinguishEmptyResultsFromMalformedResponses() = runBlocking {
        respond(200, """{"items":[]}""")
        assertEquals(emptyList<PointsEntry>(), api.pointsLedger("test-session"))
        respond(200, """{"items":[]}""")
        assertEquals(emptyList<RechargeOrder>(), api.rechargeOrders("test-session"))
        respond(200, """{"items":{}}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { api.rechargeOrders("test-session") }
    }

    @Test
    fun loadsChaoxingCourseChaptersUsingTheCatalogIdentifiers() = runBlocking {
        respond(200, """{"data":[{"courseId":81,"clazzId":"104","cpi":"207","name":"大学英语"}]}""")
        respond(200, """{"chapters":[{"title":"第一章","has_finished":true},{"name":"第二章"}]}""")

        val course = api.courses("test-session", LearningPlatform.CHAOXING).single()
        assertEquals("大学英语", course.title)
        val lessons = api.lessons("test-session", LearningPlatform.CHAOXING, course)
        assertEquals(listOf("第一章", "第二章"), lessons.map(LessonEntry::title))
        assertEquals(true, lessons.first().finished)
        assertNull(lessons.last().finished)
        assertLearningGet("/api/v1/chaoxing/courses")
        assertLearningGet("/api/v1/course/chapters/81_104_207")
    }

    @Test
    fun loadsZhihuishuTermsAndCourseContentWithAnEncodedId() = runBlocking {
        respond(
            200,
            """{"data":[{"group":"秋季学期","courses":[{"courseId":"plan/2 A","courseName":"大学物理"}]}]}""",
        )
        respond(
            200,
            """{"data":{"chapterDtos":[{"chapterName":"运动","videoDtos":[{"videoName":"速度"}]}]}}""",
        )

        val course = api.courses("test-session", LearningPlatform.ZHIHUISHU).single()
        assertEquals("秋季学期", course.group)
        assertEquals("大学物理", course.title)
        val lesson = api.lessons("test-session", LearningPlatform.ZHIHUISHU, course).single()
        assertEquals("运动", lesson.section)
        assertEquals("速度", lesson.title)
        assertLearningGet("/api/v1/course/zhihuishu/courses/grouped")
        assertLearningGet("/api/v1/course/zhihuishu/courses/plan%2F2%20A")
    }

    @Test
    fun zhihuishuSupportsAFlatCatalogFromEitherEndpoint() = runBlocking {
        val catalog = """{"courses":[{"id":1,"name":"美术鉴赏","semesterName":"春季学期"}]}"""
        respond(200, catalog)
        respond(404, "{}")
        respond(200, catalog)

        repeat(2) {
            val course = api.courses("test-session", LearningPlatform.ZHIHUISHU).single()
            assertEquals("春季学期", course.group)
        }
        assertLearningGet("/api/v1/course/zhihuishu/courses/grouped")
        assertLearningGet("/api/v1/course/zhihuishu/courses/grouped")
        assertLearningGet("/api/v1/course/zhihuishu/courses")
    }

    @Test
    fun zhihuishuReadsFlatCoursesWhenTheGroupedResponseContainsNoGroups() = runBlocking {
        respond(200, """{"groups":[],"courses":[{"id":1,"name":"美术鉴赏","semesterName":"春季学期"}]}""")
        respond(200, """{"data":{"groups":[],"courses":[{"id":2,"name":"大学物理"}]}}""")
        respond(200, """{"groups":[]}""")

        assertEquals("美术鉴赏", api.courses("test-session", LearningPlatform.ZHIHUISHU).single().title)
        assertEquals("大学物理", api.courses("test-session", LearningPlatform.ZHIHUISHU).single().title)
        assertEquals(emptyList<CourseEntry>(), api.courses("test-session", LearningPlatform.ZHIHUISHU))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun zhihuishuDoesNotFallBackWhenAGroupedResponseExplicitlyExpiresTheSession() {
        respond(404, """{"code":"AUTH_TOKEN_EXPIRED"}""")
        respond(200, """{"courses":[]}""")

        assertProblem(ApiProblem.SESSION_EXPIRED) { api.courses("test-session", LearningPlatform.ZHIHUISHU) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun retrievesIcveLessonProgressAndAttendanceWithoutSendingAnyUpdates() = runBlocking {
        respond(
            200,
            """{"courses":[{"courseId":"212+A","courseInfoId":"1&2","classId":"3 4","courseName":"电工基础","_courseType":"MOOC"}]}""",
        )
        respond(200, """{"leaves":[{"name":"实验须知","_speed":"63.5","fileType":"PDF"}]}""")
        respond(
            200,
            """{"signs":[{"teachTitle":"周一课程","myStatus":"1"},{"teachTitle":"周三课程","myStatus":0},{"teachTitle":"周五课程"}]}""",
        )

        val course = api.courses("test-session", LearningPlatform.ICVE).single()
        assertEquals("电工基础", course.title)
        val lesson = api.lessons("test-session", LearningPlatform.ICVE, course).single()
        assertEquals(64, lesson.progress)
        assertEquals("PDF", lesson.format)
        val records = api.icveAttendance("test-session", checkNotNull(course.icveCourse))
        assertEquals(
            listOf(AttendanceStatus.SIGNED, AttendanceStatus.NOT_SIGNED, AttendanceStatus.UNKNOWN),
            records.map(AttendanceEntry::status),
        )
        val query = "course_id=212%2BA&course_info_id=1%262&class_id=3%204"
        assertLearningGet("/api/v1/icve/courses")
        assertLearningGet("/api/v1/icve/chapters?$query&course_type=MOOC")
        assertLearningGet("/api/v1/icve/signs?$query")
    }

    @Test
    fun readsChaoxingAttendanceHistoryAndKeepsUnrecognizedStatusesUnknown() = runBlocking {
        respond(
            200,
            """{"data":[{"courseName":"工程制图","timestamp":"2026-01-02T12:00:00+08:00","status":"failed"},{"status":"pending"}]}""",
        )

        val records = api.chaoxingAttendance("test-session")
        assertEquals("工程制图", records.first().title)
        assertEquals("2026-01-02T12:00:00+08:00", records.first().time)
        assertEquals(listOf(AttendanceStatus.FAILED, AttendanceStatus.UNKNOWN), records.map(AttendanceEntry::status))
        assertLearningGet("/api/v1/chaoxing/history")
    }

    @Test
    fun platformAuthorizationFailureKeepsTheStudySessionAndDoesNotTryAnotherEndpoint() {
        respond(401, """{"detail":"platform authorization required"}""")
        assertProblem(ApiProblem.LEARNING_ACCESS) { api.courses("test-session", LearningPlatform.ZHIHUISHU) }
        assertEquals(1, server.requestCount)

        respond(200, """{"logged_in":false,"courses":[]}""")
        assertProblem(ApiProblem.LEARNING_ACCESS) { api.courses("test-session", LearningPlatform.ICVE) }

        respond(401, """{"detail":{"code":"AUTH_TOKEN_EXPIRED"}}""")
        assertProblem(ApiProblem.SESSION_EXPIRED) { api.chaoxingAttendance("test-session") }
    }

    @Test
    fun recognizesLegacyStudySessionErrorsOnLearningRequests() {
        respond(401, """{"detail":"Token has expired"}""")
        respond(401, """{"data":{"message":"Invalid authentication credentials."}}""")

        assertProblem(ApiProblem.SESSION_EXPIRED) { api.courses("test-session", LearningPlatform.CHAOXING) }
        assertProblem(ApiProblem.SESSION_EXPIRED) { api.chaoxingAttendance("test-session") }
    }

    @Test
    fun explicitPlatformErrorsAreKeptSeparateFromStudySessionErrors() {
        respond(401, """{"code":"PLATFORM_TOKEN_EXPIRED","detail":"Token has expired"}""")
        respond(401, """{"detail":"Platform token has expired"}""")

        assertProblem(ApiProblem.LEARNING_ACCESS) { api.courses("test-session", LearningPlatform.ICVE) }
        assertProblem(ApiProblem.LEARNING_ACCESS) { api.chaoxingAttendance("test-session") }
    }

    @Test
    fun readsPublicAnnouncementsWithoutAnAccountToken() = runBlocking {
        respond(
            200,
            """[{"title":"测试公告","content":"<p>公告正文</p>","published_at":null,"created_at":"2026-01-01"}]""",
        )

        val notice = api.announcements().single()
        assertEquals("测试公告", notice.title)
        assertEquals("<p>公告正文</p>", notice.contentHtml)
        assertEquals("2026-01-01", notice.publishedAt)
        val request = recordedRequest()
        assertEquals("/api/v1/site/announcements", request.path)
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun rejectsUnexpectedRedirectWithoutForwardingBearerHeader() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/redirected"))
        respond(200, """{"balance":0}""")

        assertProblem(ApiProblem.REJECTED) { api.balance("test-session") }
        assertEquals(1, server.requestCount)
    }

    private fun recordedRequest(): RecordedRequest =
        server.takeRequest(1, TimeUnit.SECONDS) ?: error("Expected API request")

    private fun assertLearningGet(path: String) {
        val request = recordedRequest()
        assertEquals("GET", request.method)
        assertEquals(path, request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
        assertEquals(0L, request.bodySize)
    }

    private fun assertProblem(expected: ApiProblem, call: suspend () -> Any) {
        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { call() }
        }
        assertEquals(expected, error.problem)
    }

    private fun respond(status: Int, body: String) {
        server.enqueue(MockResponse().setResponseCode(status).setBody(body))
    }
}
