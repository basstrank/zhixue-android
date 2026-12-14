package asia.iceleo.study.data

import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AccountAccessApiTest {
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
    fun registersAnInvitedAccountWithoutChangingThePassword() = runBlocking {
        respond("""{"access_token":"fixture-token","shuake_token":"fixture-platform-token"}""")

        val session = api.registerAccount(" student42 ", " sample@example.com ", " Fixture123 ", " channel-1 ")

        assertEquals("fixture-token", session.accessToken)
        assertEquals("fixture-platform-token", session.platformToken)
        val body = takePost("/api/v1/auth/register")
        assertEquals("student42", body.getString("username"))
        assertEquals("sample@example.com", body.getString("email"))
        assertEquals(" Fixture123 ", body.getString("password"))
        assertEquals("channel-1", body.getString("invite_code"))
    }

    @Test
    fun registersAnUninvitedAccountWithAnExplicitNullInvite() = runBlocking {
        respond("""{"token":"fixture-token"}""")

        val session = api.registerAccount("student42", "sample@example.com", "Fixture123", " ")

        assertEquals("fixture-token", session.accessToken)
        val body = takePost("/api/v1/auth/register")
        assertTrue(body.has("invite_code"))
        assertTrue(body.isNull("invite_code"))
    }

    @Test
    fun doesNotConfirmRegistrationWithoutTheExpectedAccessToken() {
        respond("""{"success":true}""")

        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { api.registerAccount("student42", "sample@example.com", "Fixture123", "") }
        }
        assertEquals(ApiProblem.INVALID_RESPONSE, error.problem)
    }

    @Test
    fun sendsTheRecoveryEmailToThePasswordCodeEndpoint() = runBlocking {
        respond("""{"message":"Code sent"}""")

        api.sendPasswordResetCode(" sample@example.com ")

        val body = takePost("/api/v1/auth/password/forgot/send-code")
        assertEquals(setOf("email"), body.keys().asSequence().toSet())
        assertEquals("sample@example.com", body.getString("email"))
    }

    @Test
    fun acceptsAConfirmedCodeSendWithNoResponseBody() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))

        api.sendPasswordResetCode("sample@example.com")

        assertEquals("sample@example.com", takePost("/api/v1/auth/password/forgot/send-code").getString("email"))
    }

    @Test
    fun doesNotConfirmASentCodeWhenTheServiceReportsFalseStatus() {
        respond("""{"status":false,"message":"Code not sent"}""")

        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { api.sendPasswordResetCode("sample@example.com") }
        }
        assertEquals(ApiProblem.REJECTED, error.problem)
    }

    @Test
    fun resetsThePasswordWithTheVerificationCodeIncludingItsLeadingZero() = runBlocking {
        respond("""{"message":"Password reset"}""")

        api.resetAccountPassword("sample@example.com", " 012345 ", " Fixture123 ")

        val body = takePost("/api/v1/auth/password/forgot/verify")
        assertEquals(setOf("email", "code", "new_password"), body.keys().asSequence().toSet())
        assertEquals("sample@example.com", body.getString("email"))
        assertEquals("012345", body.getString("code"))
        assertEquals(" Fixture123 ", body.getString("new_password"))
    }

    @Test
    fun doesNotConfirmAResetWhenTheServiceReportsFailure() {
        respond("""{"success":false,"message":"Code expired"}""")

        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { api.resetAccountPassword("sample@example.com", "012345", "Fixture123") }
        }
        assertEquals(ApiProblem.REJECTED, error.problem)
    }

    @Test
    fun readsThePublicRegistrationBonusFromThePointsConfiguration() = runBlocking {
        respond("""{"register_bonus":48.8,"points_per_yuan":20}""")

        assertEquals(BigDecimal("48.8"), api.registrationBonus())

        val request = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("/api/v1/points/config", request.path)
        assertEquals("GET", request.method)
        assertNull(request.getHeader("Authorization"))
    }

    private fun respond(body: String) {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))
    }

    private fun takePost(path: String): JSONObject {
        val request = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals(path, request.path)
        assertEquals("POST", request.method)
        assertNull(request.getHeader("Authorization"))
        return JSONObject(request.body.readUtf8())
    }
}

class AccountAccessValidationTest {
    @Test
    fun checksTheRegistrationUsernameLengthAndAlphabet() {
        assertNull(accountUsernameError(" abc "))
        assertNull(accountUsernameError("a".repeat(30)))
        listOf("ab", "a".repeat(31), "ABC", "abc_123").forEach {
            assertNotNull(accountUsernameError(it))
        }
    }

    @Test
    fun checksTheRequiredPasswordLengthAndCharacterClasses() {
        assertNull(accountPasswordError("Abc12345"))
        listOf("Abc1234", "abc12345", "ABC12345", "Abcdefgh").forEach {
            assertNotNull(accountPasswordError(it))
        }
    }

    @Test
    fun checksTheEmailBeforeRegistrationOrRequestingACode() {
        assertNull(accountEmailError(" name+tag@example.com "))
        listOf("", "sample", "sample@example", "bad name@example.com").forEach {
            assertNotNull(accountEmailError(it))
        }
    }

    @Test
    fun acceptsACodeOrAnInvitationFromTheOfficialRegistrationPage() {
        assertEquals("channel-1", registrationInvitation(" channel-1 "))
        assertEquals("test+code", registrationInvitation("https://study.iceleo.asia/register?invite=test%2Bcode"))
        assertNull(registrationInvitation("https://example.com/register?invite=test"))
        assertNull(registrationInvitation("https://study.iceleo.asia/register"))
    }
}
