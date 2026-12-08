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
