package asia.iceleo.study.data

import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class SignShareApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: StudyApi
    private lateinit var share: SignShareApi

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
        api = StudyApi(server.url("/api/v1").toString())
        share = SignShareApi(api, "test-session")
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    @Test
    fun readsTheOfferedAccountsWithTheirLabelsAndPasswordFlag() = runBlocking {
        respond(
            200,
            """{"accounts":[
                {"username":"demo-student","label":"张三","has_password":true},
                {"username":"demo-second","has_password":false},
                {"username":"demo-student","label":"重复"}
            ]}""",
        )

        val accounts = share.accounts()

        assertEquals(2, accounts.size)
        assertEquals(SignShareAccount("demo-student", "张三", true), accounts[0])
        assertEquals(SignShareAccount("demo-second", "demo-second", false), accounts[1])
        val request = recordedRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/signshare/accounts", request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
    }

    @Test
    fun anEmptyAccountListIsAnAnswerRatherThanAFailure() = runBlocking {
        respond(200, """{"accounts":[]}""")
        assertEquals(emptyList<SignShareAccount>(), share.accounts())
    }

    @Test
    fun createsOneRoundForTheSelectedAccountWithoutAPhotoByDefault() = runBlocking {
        respond(
            200,
            """{"token":"demo_share_001","url":"/api/v1/signshare/page?token=demo_share_001",""" +
                """"expires_at":"2030-01-02T04:20:00+00:00","total":1}""",
        )

        val link = share.create("demo-student", 20, true)

        assertEquals("demo_share_001", link.token)
        assertEquals("https://sign.vbetue.cn/api/v1/signshare/page?token=demo_share_001", link.url)
        assertEquals(Instant.parse("2030-01-02T04:20:00Z"), link.expiresAt)
        val request = recordedRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/signshare/create", request.path)
        val body = JSONObject(request.body.readUtf8())
        assertEquals(0, body.getJSONObject("task").length())
        assertEquals(1, body.getJSONArray("accounts").length())
        assertEquals("demo-student", body.getJSONArray("accounts").getString(0))
        assertEquals(20, body.getInt("ttl_minutes"))
        assertEquals(true, body.getBoolean("dynamic_qr"))
        assertFalse(body.has("face_photo"))
    }

    @Test
    fun theLinkAndTokenNeverAppearInItsDescription() = runBlocking {
        respond(
            200,
            """{"token":"demo_share_001","url":"/api/v1/signshare/page?token=demo_share_001",""" +
                """"expires_at":"2030-01-02T04:20:00+00:00","total":1}""",
        )
        val link = share.create("demo-student", 20, true)
        assertFalse(link.toString().contains("demo_share_001"))
        assertFalse(link.toString().contains("sign.vbetue.cn"))
    }

    @Test
    fun refusesAnInvalidValidityOrAccountBeforeSendingAnything() {
        for (ttl in listOf(0, 41, -1)) {
            assertProblem(ApiProblem.REJECTED) { share.create("demo-student", ttl, true) }
        }
        assertProblem(ApiProblem.REJECTED) { share.create("  ", 20, true) }
        assertProblem(ApiProblem.REJECTED) { share.create(" demo-student ", 20, true) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun acceptsTheShortestAndLongestValidity() = runBlocking {
        for (ttl in listOf(1, 40)) {
            respond(
                200,
                """{"token":"demo_share_001","url":"/api/v1/signshare/page?token=demo_share_001",""" +
                    """"expires_at":"2030-01-02T04:20:00+00:00","total":1}""",
            )
            share.create("demo-student", ttl, false)
            val body = JSONObject(recordedRequest().body.readUtf8())
            assertEquals(ttl, body.getInt("ttl_minutes"))
            assertEquals(false, body.getBoolean("dynamic_qr"))
        }
    }

    @Test
    fun refusesAnyShareAddressThatIsNotThisRoundsFriendPage() {
        val valid = """{"token":"demo_share_001","expires_at":"2030-01-02T04:20:00+00:00","total":1,"url":"""
        val rejected = listOf(
            "https://evil.example/api/v1/signshare/page?token=demo_share_001",
            "//evil.example/api/v1/signshare/page?token=demo_share_001",
            "/api/v1/signshare/page?token=demo_share_001&extra=1",
            "/api/v1/signshare/page?token=other_token",
            "/api/v1/signshare/page?token=demo_share_001#fragment",
            "/api/v1/signshare/other?token=demo_share_001",
            "/api/v1/signshare/page/../other?token=demo_share_001",
        )
        for (url in rejected) {
            respond(200, valid + "\"$url\"}")
            assertProblem(ApiProblem.INVALID_RESPONSE) { share.create("demo-student", 20, true) }
        }
        respond(200, """{"token":"demo share","url":"/api/v1/signshare/page?token=demo share",""" +
            """"expires_at":"2030-01-02T04:20:00+00:00","total":1}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { share.create("demo-student", 20, true) }
        respond(200, """{"token":"demo_share_001","url":"/api/v1/signshare/page?token=demo_share_001",""" +
            """"expires_at":"2030-01-02T04:20:00+00:00","total":2}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { share.create("demo-student", 20, true) }
        respond(200, """{"token":"demo_share_001","url":"/api/v1/signshare/page?token=demo_share_001",""" +
            """"expires_at":"2030-01-02 04:20:00","total":1}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { share.create("demo-student", 20, true) }
        assertEquals(10, server.requestCount)
    }

    @Test
    fun sendsThePickedPhotoOnceAsADataUriAndRefusesUnsupportedOrOversizedOnes() = runBlocking {
        respond(
            200,
            """{"token":"demo_share_001","url":"/api/v1/signshare/page?token=demo_share_001",""" +
                """"expires_at":"2030-01-02T04:20:00+00:00","total":1}""",
        )
        val photo = SignSharePhoto("image/png", byteArrayOf(1, 2, 3, 4))

        share.create("demo-student", 20, true, photo)

        val body = JSONObject(recordedRequest().body.readUtf8())
        assertEquals("data:image/png;base64,AQIDBA==", body.getString("face_photo"))
        assertProblem(ApiProblem.REJECTED) { share.create("demo-student", 20, true, SignSharePhoto("image/gif", byteArrayOf(1))) }
        assertProblem(ApiProblem.REQUEST_TOO_LARGE) {
            share.create("demo-student", 20, true, SignSharePhoto("image/jpeg", ByteArray(SIGN_SHARE_MAX_PHOTO_BYTES + 1)))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun readsThePhotoMetadataOfTheCurrentAccount() = runBlocking {
        respond(200, """{"has_photo":true}""")
        assertEquals(true, share.facePhoto().hasPhoto)
        assertEquals("/api/v1/face-photo", recordedRequest().path)

        respond(200, """{}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { share.facePhoto() }
    }

    @Test
    fun readsWaitingRunningRescanAndFinishedProgress() = runBlocking {
        respond(
            200,
            """{"status":"waiting","message":"","cursor":0,"total":1,"dynamic_qr":true,"can_retry":false,"all_done":false,"items":[{"label":"demo-student","result":null}]}""",
        )
        val waiting = share.status("demo_share_001")
        assertEquals("waiting", waiting.status)
        assertNull(waiting.resultStatus)
        assertEquals(0, waiting.cursor)
        assertEquals(1, waiting.total)
        assertEquals(true, waiting.dynamicQr)
        val request = recordedRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/signshare/status?token=demo_share_001", request.path)

        respond(
            200,
            """{"status":"awaiting_new_qr","message":"二维码已过期，请在当前链接重新扫码","cursor":0,"total":1,""" +
                """"dynamic_qr":true,"can_retry":true,"all_done":false,""" +
                """"items":[{"label":"demo-student","result":{"status":"retry_qr","message":"二维码已过期"}}]}""",
        )
        val rescan = share.status("demo_share_001")
        assertEquals("awaiting_new_qr", rescan.status)
        assertEquals(true, rescan.canRetry)
        assertEquals("retry_qr", rescan.resultStatus)
        assertEquals("二维码已过期", rescan.resultMessage)

        respond(
            200,
            """{"status":"done","cursor":1,"total":1,"dynamic_qr":true,"can_retry":false,"all_done":true,""" +
                """"items":[{"label":"demo-student","result":{"status":"skipped","message":"已签过"}}]}""",
        )
        val done = share.status("demo_share_001")
        assertEquals("done", done.status)
        assertEquals(true, done.allDone)
        assertEquals(1, done.cursor)
        assertEquals("skipped", done.resultStatus)
    }

    @Test
    fun refusesProgressThatDoesNotBelongToASingleAccountRound() {
        val base = """"status":"waiting","cursor":0,"total":1,"can_retry":false,"all_done":false,"""
        respond(200, "{$base\"items\":[]}")
        assertProblem(ApiProblem.INVALID_RESPONSE) { share.status("demo_share_001") }
        respond(200, "{$base\"items\":[{\"result\":null},{\"result\":null}]}")
        assertProblem(ApiProblem.INVALID_RESPONSE) { share.status("demo_share_001") }
        respond(200, """{"status":"waiting","cursor":2,"total":1,"can_retry":false,"all_done":false,"items":[]}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { share.status("demo_share_001") }
        respond(200, """{"status":"waiting","cursor":0,"total":2,"can_retry":false,"all_done":false,"items":[]}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { share.status("demo_share_001") }
        respond(200, """{"status":"waiting","cursor":"0","total":1,"can_retry":false,"all_done":false,"items":[]}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { share.status("demo_share_001") }
        assertEquals(5, server.requestCount)
    }

    @Test
    fun keepsTheHttpStatusThatSeparatesAnExpiredLinkFromAnExpiredSession() {
        respond(404, """{"detail":"not found"}""")
        val missing = assertThrows(StudyApiException::class.java) { runBlocking { share.status("demo_share_001") } }
        assertEquals(ApiProblem.REJECTED, missing.problem)
        assertEquals(404, missing.httpStatus)

        respond(410, """{"detail":"revoked"}""")
        val revoked = assertThrows(StudyApiException::class.java) { runBlocking { share.status("demo_share_001") } }
        assertEquals(410, revoked.httpStatus)

        respond(403, """{"detail":"forbidden"}""")
        val forbidden = assertThrows(StudyApiException::class.java) { runBlocking { share.status("demo_share_001") } }
        assertEquals(403, forbidden.httpStatus)

        respond(422, """{"detail":"invalid"}""")
        val invalid = assertThrows(StudyApiException::class.java) { runBlocking { share.status("demo_share_001") } }
        assertEquals(422, invalid.httpStatus)

        respond(429, "{}")
        assertProblem(ApiProblem.RATE_LIMITED) { share.status("demo_share_001") }

        respond(401, """{"detail":"invalid token"}""")
        val expired = assertThrows(StudyApiException::class.java) { runBlocking { share.status("demo_share_001") } }
        assertEquals(ApiProblem.SESSION_EXPIRED, expired.problem)
        assertEquals(401, expired.httpStatus)
        assertEquals(6, server.requestCount)
    }

    @Test
    fun aCreationThatAlsoFailsAuthenticationStillExpiresTheStudySession() {
        respond(401, """{"detail":"invalid token"}""")
        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { share.create("demo-student", 20, true) }
        }
        assertEquals(ApiProblem.SESSION_EXPIRED, error.problem)
        assertEquals(401, error.httpStatus)
    }

    @Test
    fun revokesWithAnEmptyBodyAndOnlyAcceptsAnExplicitConfirmation() = runBlocking {
        respond(200, """{"ok":true}""")
        share.revoke("demo_share_001")
        val request = recordedRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/signshare/revoke?token=demo_share_001", request.path)
        assertEquals(0L, request.bodySize)

        respond(200, """{"ok":false}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { share.revoke("demo_share_001") }
    }

    @Test
    fun refusesAStatusOrRevokeTokenThatIsNotAShareToken() {
        for (token in listOf("", "a b", "token/../other", "x".repeat(129))) {
            assertProblem(ApiProblem.REJECTED) { share.status(token) }
            assertProblem(ApiProblem.REJECTED) { share.revoke(token) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aCreateWhoseAnswerNeverArrivesIsNotReportedAsAPlainNetworkError() {
        val offline = SignShareApi(StudyApi(server.url("/api/v1").toString(), networkAvailable = { false }), "session")
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { offline.create("demo-student", 20, true) }
        }
        assertEquals(ApiProblem.UNCONFIRMED_WRITE, error.problem)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun offlineBeforeTheRequestLeavesNoUnconfirmedRound() {
        val offline = SignShareApi(
            StudyApi(networkAvailable = { false }, openConnection = { throw java.io.IOException() }),
            "session",
        )
        assertProblem(ApiProblem.OFFLINE) { offline.create("demo-student", 20, true) }
        assertEquals(0, server.requestCount)
    }

    private fun recordedRequest(): RecordedRequest =
        server.takeRequest(1, TimeUnit.SECONDS) ?: error("Expected API request")

    private fun assertProblem(expected: ApiProblem, call: suspend () -> Any) {
        val error = assertThrows(StudyApiException::class.java) { runBlocking { call() } }
        assertEquals(expected, error.problem)
    }

    private fun respond(status: Int, body: String) {
        server.enqueue(MockResponse().setResponseCode(status).setBody(body))
    }
}
