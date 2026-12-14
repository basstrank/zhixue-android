package asia.iceleo.study.data

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class AccountSettingsApiTest {
    private val server = MockWebServer().apply { start() }
    private val api = AccountSettingsApi(StudyApi(server.url("/api/v1").toString()), "fixture-token")

    @After
    fun closeServer() = server.shutdown()

    @Test
    fun readsAccountProfileAndSavesOnlyTheNewEmail() = runBlocking {
        reply("""{"email":"old@example.com","username":"test-user","has_password":true}""")
        reply("""{"email":"New@example.com"}""")

        val profile = api.profile()
        assertEquals("old@example.com", profile.email)
        assertEquals("test-user", profile.username)
        assertEquals(true, profile.hasPassword)
        assertEquals("/api/v1/auth/account", takeRequest().path)
        assertEquals("New@example.com", api.updateEmail("new@example.com"))
        val request = takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/auth/account/email", request.path)
        val body = JSONObject(request.body.readUtf8())
        assertEquals(setOf("email"), body.keys().asSequence().toSet())
        assertEquals("new@example.com", body.getString("email"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun confirmsAnEmptyEmailUpdateResponseWithAnAuthoritativeProfileRead() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        reply("""{"email":"New@example.com","username":"test-user","has_password":true}""")

        assertEquals("New@example.com", api.updateEmail("new@example.com"))
        val update = takeRequest()
        assertEquals("POST", update.method)
        assertEquals("/api/v1/auth/account/email", update.path)
        val profile = takeRequest()
        assertEquals("GET", profile.method)
        assertEquals("/api/v1/auth/account", profile.path)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun rejectsAMessageOnlyEmailUpdateWhenTheProfileStillHasTheOldAddress() {
        reply("""{"message":"该邮箱已被使用"}""")
        reply("""{"email":"old@example.com","username":"test-user","has_password":true}""")

        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { api.updateEmail("new@example.com") }
        }
        assertEquals(ApiProblem.REJECTED, error.problem)
        assertEquals("POST", takeRequest().method)
        assertEquals("GET", takeRequest().method)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun rejectsACanonicalUpdateResponseForADifferentEmail() {
        reply("""{"email":"someone-else@example.com"}""")

        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { api.updateEmail("new@example.com") }
        }
        assertEquals(ApiProblem.REJECTED, error.problem)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun rejectsAMalformedCanonicalEmailInTheUpdateResponse() {
        reply("""{"email":"invalid address"}""")

        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { api.updateEmail("new@example.com") }
        }
        assertEquals(ApiProblem.INVALID_RESPONSE, error.problem)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun submitsAccountPasswordWithoutTrimmingAndRejectsApplicationErrors() {
        reply("""{"status":false,"message":"dummy-current-password"}""")

        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { api.updatePassword(" dummy-current-password ", " FixtureNew123 ") }
        }
        assertEquals(ApiProblem.REJECTED, error.problem)
        assertFalse(error.toString().contains("dummy-current-password"))
        val request = takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/auth/account/password", request.path)
        val body = JSONObject(request.body.readUtf8())
        assertEquals(" dummy-current-password ", body.getString("old_password"))
        assertEquals(" FixtureNew123 ", body.getString("new_password"))
    }

    @Test
    fun readsOpaqueVaultIdsAndKeepsPasswordsOutOfModelDescriptions() = runBlocking {
        reply("""{"items":[{"id":"record/1 ?","platform":"chaoxing","username":"student","password":" fixture-pass ","updated_at":"2026-01-01"},{"id":12,"platform":"icve","username":"student","password":"another-fixture"}]}""")
        server.enqueue(MockResponse().setResponseCode(204))

        val entries = api.vaultItems()
        assertEquals(listOf("record/1 ?", "12"), entries.map(VaultItem::id))
        assertEquals(" fixture-pass ", entries.first().password)
        assertFalse(entries.toString().contains("fixture-pass"))
        assertEquals("/api/v1/vault", takeRequest().path)

        api.deleteVaultItem(entries.first().id)
        val request = takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/vault/record%2F1%20%3F", request.path)
        assertEquals(0L, request.bodySize)
    }

    @Test
    fun usesServerReturnedWeChatStateAndChecksScanByOpaqueCode() = runBlocking {
        reply("""{"configured":true,"bound":true,"uid_masked":"UID_…7890","receive_enabled":false}""")
        reply("""{"receive_enabled":true}""")
        reply("""{"bound":true,"uid_masked":"UID_…7890"}""")

        val settings = api.wechat()
        assertEquals("UID_…7890", settings.maskedUid)
        assertEquals(false, settings.enabled)
        assertEquals("/api/v1/wxpusher/config", takeRequest().path)
        val change = api.enableWechat(true)
        assertEquals(true, change.enabled)
        assertEquals(true, change.confirmed)
        val request = takeRequest()
        assertEquals("/api/v1/wxpusher/enable", request.path)
        assertEquals("POST", request.method)
        assertEquals(true, JSONObject(request.body.readUtf8()).getBoolean("enabled"))
        assertEquals("UID_…7890", api.wechatScanStatus("a+b/c?")?.maskedUid)
        assertEquals("/api/v1/wxpusher/scan-status?code=a%2Bb%2Fc%3F", takeRequest().path)
    }

    @Test
    fun keepsTheReturnedWeChatStateWhenTheRequestedChangeWasNotConfirmed() = runBlocking {
        reply("""{"receive_enabled":false}""")

        val change = api.enableWechat(true)

        assertFalse(change.enabled)
        assertFalse(change.confirmed)
        val request = takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/wxpusher/enable", request.path)
        assertEquals(true, JSONObject(request.body.readUtf8()).getBoolean("enabled"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun masksTheQqIdentifierAndUsesOnlyTheKnownUnbindEndpoint() = runBlocking {
        reply("""{"enabled":true,"binding":{"nickname":"Test QQ","openid":"123456-middle-7890","created_at":"2026-01-01"}}""")
        reply("{}")

        assertEquals("123456…7890", api.qqBinding().binding?.maskedOpenId)
        assertEquals("/api/v1/auth/qq/binding", takeRequest().path)
        api.unbindQq()
        val request = takeRequest()
        assertEquals("/api/v1/auth/qq/bind", request.path)
        assertEquals("DELETE", request.method)
    }

    private fun reply(body: String) {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))
    }

    private fun takeRequest(): RecordedRequest = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS)).also {
        assertEquals("Bearer fixture-token", it.getHeader("Authorization"))
    }
}
