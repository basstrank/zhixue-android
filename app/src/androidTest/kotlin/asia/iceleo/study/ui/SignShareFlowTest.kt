package asia.iceleo.study.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.SavedStudySession
import asia.iceleo.study.data.SignSharePhoto
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.StudySessionStore
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the single-account sign share through the real app entry with a simulated server. No real
 * account, sign-in, billing or link delivery happens: every request is answered locally and the
 * share and open intents are inspected without being sent.
 */
@RunWith(AndroidJUnit4::class)
class SignShareFlowTest {
    @get:Rule val compose = createComposeRule()

    private val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
    private val session = StudySession("fixture-session", null)
    private val requests = Collections.synchronizedList(mutableListOf<Recorded>())
    private var accounts = """{"accounts":[{"username":"demo-student","label":"张三","has_password":true}]}"""
    private var createResponse = validCreate
    private var statusResponder: (Int) -> Pair<Int, String> = { waitingStatus }
    private var revokeResponse: Pair<Int, String> = 200 to """{"ok":true}"""
    private var facePhoto = 200 to """{"has_photo":false}"""
    private val statusReads = AtomicInteger()
    private val historyReads = AtomicInteger()
    private lateinit var model: StudyViewModel

    private data class Recorded(val method: String, val path: String, val body: String)

    private inner class FakeConnection(url: URL) : HttpURLConnection(url) {
        private val body = ByteArrayOutputStream()
        private var payload = ""

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream = body

        override fun getResponseCode(): Int {
            val path = url.path.removePrefix("/api/v1") + (url.query?.let { "?$it" } ?: "")
            val sent = body.toString("UTF-8")
            requests.add(Recorded(requestMethod, path, sent))
            val (status, text) = respond(requestMethod, path, sent)
            payload = text
            return status
        }

        override fun getInputStream(): InputStream = payload.byteInputStream()
        override fun getErrorStream(): InputStream = payload.byteInputStream()
    }

    private fun respond(method: String, path: String, body: String): Pair<Int, String> = when {
        path == "/points/balance" -> 200 to """{"balance":"0"}"""
        path == "/chaoxing/courses" -> 200 to """{"courses":[]}"""
        path == "/chaoxing/history" -> {
            historyReads.incrementAndGet()
            200 to """{"data":[]}"""
        }
        path == "/chaoxing/tasks" -> 200 to """{"data":[]}"""
        path == "/chaoxing/chat-activities" -> 200 to """{"data":[]}"""
        path == "/signshare/accounts" -> 200 to accounts
        path == "/face-photo" -> facePhoto
        path == "/signshare/create" -> createResponse
        path.startsWith("/signshare/status") -> statusResponder(statusReads.incrementAndGet())
        path.startsWith("/signshare/revoke") -> revokeResponse
        else -> 200 to "{}"
    }

    private fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)

    private fun start(openTab: Boolean = true, independent: Boolean = false) {
        val store = object : StudySessionStore {
            override suspend fun load() = SavedStudySession("fixture@example.com", session)
            override suspend fun save(value: SavedStudySession) = true
            override suspend fun clear() = true
        }
        val api = StudyApi(networkAvailable = { true }, openConnection = { url -> FakeConnection(url) })
        main {
            val factory = viewModelFactory { initializer { StudyViewModel(store, api) } }
            model = ViewModelProvider(owner, factory)[StudyViewModel::class.java]
        }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("学习服务").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("学习服务").performClick()
        if (independent) {
            compose.onNodeWithText("代签").performScrollTo().performClick()
            return
        }
        compose.onAllNodesWithText("签到记录")[0].performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("单账户代签").fetchSemanticsNodes().isNotEmpty() }
        if (openTab) compose.onNodeWithText("单账户代签").performScrollTo().performClick()
    }
    @Test
    fun independentEntryOpensSignShareDirectly() {
        start(independent = true)
        compose.waitUntil(15_000) { compose.onAllNodesWithText("生成帮签链接").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("生成帮签链接").performScrollTo().assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("手动签到").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("帮TA代签").fetchSemanticsNodes().isEmpty())
    }

    @After
    fun finish() {
        main { owner.viewModelStore.clear() }
    }

    private fun count(path: String): Int = synchronized(requests) { requests.count { it.path.startsWith(path) } }

    private fun bodyOf(path: String): JSONObject = synchronized(requests) {
        requests.last { it.path == path }.body.let(::JSONObject)
    }

    private fun createButton() = compose.onNodeWithText("生成帮签链接")

    private fun chooseAccount(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun typeValidity(text: String) {
        compose.onNodeWithText("有效期（分钟）").performScrollTo().performTextClearance()
        if (text.isNotEmpty()) compose.onNodeWithText("有效期（分钟）").performTextInput(text)
    }

    @Test
    fun theShareTabOpensFromTheRealEntryAndTheSixOriginalTabsStillWork() {
        start(openTab = false)
        listOf("手动签到", "单账户代签", "待处理", "群聊签到", "活动监控", "签到记录", "账号").forEach { label ->
            assertTrue(label, compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty())
        }
        compose.onNodeWithText("手动签到").performClick()
        assertTrue(compose.onAllNodesWithText("待签到活动").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("待处理").performClick()
        assertTrue(compose.onAllNodesWithText("课程与班级待签到").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("群聊签到").performClick()
        assertTrue(compose.onAllNodesWithText("账号可见的群聊活动").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("活动监控").performClick()
        assertTrue(compose.onAllNodesWithText("监控到的活动").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("签到记录").performClick()
        assertTrue(compose.onAllNodesWithText("后台任务历史").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("账号").performClick()
        assertTrue(compose.onAllNodesWithText("打开学习通登录").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("单账户代签").performScrollTo().performClick()
        compose.onNodeWithText("生成帮签链接").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun anEmptyAccountListGuidesToThePlatformLoginAndRefreshes() {
        accounts = """{"accounts":[]}"""
        start()
        compose.onNodeWithText("暂无可用的学习通账号").assertIsDisplayed()
        compose.onNodeWithText("打开学习通登录").assertIsDisplayed()
        createButton().performScrollTo().assertIsNotEnabled()

        accounts = """{"accounts":[{"username":"demo-student","label":"张三","has_password":true}]}"""
        compose.onAllNodesWithText("刷新")[0].performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("张三").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("张三").assertIsDisplayed()
    }

    @Test
    fun onlyTheSelectedAccountIsSubmittedOnceWithTheDefaultValidity() {
        accounts = """{"accounts":[
            {"username":"demo-student","label":"张三","has_password":true},
            {"username":"demo-second","label":"李四","has_password":true}
        ]}"""
        start()
        chooseAccount("李四")
        createButton().performScrollTo().performClick()
        compose.waitUntil(10_000) { count("/signshare/create") >= 1 }
        // A second attempt after the round exists must not send anything.
        main { assertFalse(model.createSignShareLink()) }

        assertEquals(1, count("/signshare/create"))
        val body = bodyOf("/signshare/create")
        assertEquals(1, body.getJSONArray("accounts").length())
        assertEquals("demo-second", body.getJSONArray("accounts").getString(0))
        assertEquals(20, body.getInt("ttl_minutes"))
        assertEquals(true, body.getBoolean("dynamic_qr"))
        assertFalse(body.has("face_photo"))
        assertEquals(0, body.getJSONObject("task").length())
    }

    @Test
    fun aRepeatedCreateWhileTheFirstIsInFlightSendsASingleRequest() {
        start()
        chooseAccount("张三")
        main {
            assertTrue(model.createSignShareLink())
            assertFalse(model.createSignShareLink())
        }
        compose.waitUntil(10_000) { count("/signshare/create") >= 1 }
        assertEquals(1, count("/signshare/create"))
    }

    @Test
    fun validityOutsideOneToFortyIsRefusedAndBothBoundsAreAccepted() {
        start()
        // Without a selected account the round cannot start at all.
        createButton().performScrollTo().assertIsNotEnabled()
        chooseAccount("张三")
        typeValidity("0")
        createButton().performScrollTo().assertIsNotEnabled()
        typeValidity("41")
        createButton().performScrollTo().assertIsNotEnabled()
        typeValidity("")
        createButton().performScrollTo().assertIsNotEnabled()
        typeValidity("abc")
        createButton().performScrollTo().assertIsNotEnabled()
        typeValidity("1")
        createButton().performScrollTo().assertIsEnabled()
        typeValidity("40")
        createButton().performScrollTo().assertIsEnabled()

        createButton().performScrollTo().performClick()
        compose.waitUntil(10_000) { count("/signshare/create") >= 1 }
        assertEquals(40, bodyOf("/signshare/create").getInt("ttl_minutes"))
    }

    @Test
    fun theValidatedLinkIsTheOnlyAddressUsedForCopyShareAndOpen() {
        start()
        chooseAccount("张三")
        createButton().performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(shareUrl).fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithText(shareUrl).assertIsDisplayed()
        val share = SignShareIntents.share(shareUrl)
        assertEquals(android.content.Intent.ACTION_SEND, share.action)
        assertEquals("text/plain", share.type)
        assertEquals(shareUrl, share.getStringExtra(android.content.Intent.EXTRA_TEXT))
        val open = SignShareIntents.open(shareUrl)
        assertEquals(android.content.Intent.ACTION_VIEW, open.action)
        assertEquals(shareUrl, open.data.toString())
        assertTrue(shareUrl.startsWith("https://sign.vbetue.cn/api/v1/signshare/page?token="))
    }

    @Test
    fun aForeignOrMismatchedAddressIsNeverShownOrShared() {
        createResponse = 200 to """{"token":"demo_share_001","expires_at":"2030-01-02T04:20:00+00:00","total":1,""" +
            """"url":"https://evil.example/api/v1/signshare/page?token=demo_share_001"}"""
        start()
        chooseAccount("张三")
        createButton().performScrollTo().performClick()
        compose.waitUntil(10_000) { count("/signshare/create") >= 1 }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("创建请求可能已送达", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, compose.onAllNodesWithText("复制链接").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("evil.example", substring = true).fetchSemanticsNodes().size)
        createButton().performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun waitingRescanAndSuccessKeepOneRoundRefreshHistoryAndStopPolling() {
        statusResponder = { read ->
            when (read) {
                1 -> waitingStatus
                2 -> 200 to progress("ready", canRetry = false, allDone = false, result = null)
                3 -> 200 to progress("running", canRetry = false, allDone = false, result = null)
                4 -> 200 to """{"status":"awaiting_new_qr","message":"二维码已过期，请在当前链接重新扫码","cursor":0,""" +
                    """"total":1,"dynamic_qr":true,"can_retry":true,"all_done":false,""" +
                    """"items":[{"label":"demo-student","result":{"status":"retry_qr","message":"二维码已过期"}}]}"""
                else -> 200 to progress("done", canRetry = false, allDone = true, result = """{"status":"success"}""")
            }
        }
        start()
        chooseAccount("张三")
        createButton().performScrollTo().performClick()
        compose.waitUntil(60_000) {
            compose.onAllNodesWithText("签到成功，已刷新签到记录。").fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals(1, count("/signshare/create"))
        assertTrue("history must be refreshed after a success", historyReads.get() >= 2)
        compose.onNodeWithText("新建帮签").performScrollTo().assertIsDisplayed()
        Thread.sleep(4_000)
        val settled = count("/signshare/status")
        Thread.sleep(6_000)
        assertEquals("a finished round must stop polling", settled, count("/signshare/status"))
    }

    @Test
    fun aSkippedResultIsNotReportedAsASuccess() {
        statusResponder = {
            200 to progress("done", canRetry = false, allDone = true, result = """{"status":"skipped","message":"已签过"}""")
        }
        start()
        chooseAccount("张三")
        createButton().performScrollTo().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("已跳过本次签到。").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, compose.onAllNodesWithText("签到成功", substring = true).fetchSemanticsNodes().size)
        assertEquals(1, historyReads.get())
        compose.onNodeWithText("新建帮签").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aMissingResultAsksForTheRecordsInsteadOfClaimingSuccess() {
        statusResponder = { 200 to progress("done", canRetry = false, allDone = true, result = null) }
        start()
        chooseAccount("张三")
        createButton().performScrollTo().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("任务已结束，但未返回签到结果", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, compose.onAllNodesWithText("签到成功", substring = true).fetchSemanticsNodes().size)
        assertEquals(1, historyReads.get())
    }

    @Test
    fun revokingEndsTheRoundAndLateProgressCannotRestoreIt() {
        statusResponder = { 200 to progress("running", canRetry = false, allDone = false, result = null) }
        start()
        chooseAccount("张三")
        createButton().performScrollTo().performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithText("撤销链接").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithText("撤销链接").performScrollTo().performClick()
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText("帮签链接已撤销，本轮结束。").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, count("/signshare/revoke"))
        assertEquals(0, compose.onAllNodesWithText("复制链接").fetchSemanticsNodes().size)
        compose.onNodeWithText("新建帮签").performScrollTo().assertIsDisplayed()
        Thread.sleep(4_000)
        val settled = count("/signshare/status")
        Thread.sleep(6_000)
        assertEquals("a revoked round must stop polling", settled, count("/signshare/status"))
    }

    @Test
    fun aServerFailureOnCreateIsNeverRepeatedWithoutAnExplicitDecision() {
        createResponse = 503 to "{}"
        start()
        chooseAccount("张三")
        createButton().performScrollTo().performClick()
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText("创建请求可能已送达", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, count("/signshare/create"))
        createButton().performScrollTo().assertIsNotEnabled()

        compose.onNodeWithText("已核对，重新发起").performScrollTo().performClick()
        createResponse = validCreate
        createButton().performScrollTo().assertIsEnabled()
        createButton().performScrollTo().performClick()
        compose.waitUntil(10_000) { count("/signshare/create") >= 2 }
        assertEquals(2, count("/signshare/create"))
    }

    @Test
    fun aRateLimitedStatusReadKeepsTheRoundAndDelaysTheNextOne() {
        statusResponder = { read ->
            if (read == 1) 429 to "{}" else 200 to progress("running", canRetry = false, allDone = false, result = null)
        }
        start()
        chooseAccount("张三")
        createButton().performScrollTo().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("查询过于频繁，已延后重试。").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(shareUrl).assertIsDisplayed()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("正在处理签到。").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, count("/signshare/create"))
    }

    @Test
    fun anExpiredStudySessionSignsOutWithoutReportingTheLinkAsExpired() {
        statusResponder = { 401 to """{"detail":"invalid token"}""" }
        start()
        chooseAccount("张三")
        createButton().performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("创建账号").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodesWithText("帮签链接已过期").fetchSemanticsNodes().size)
    }

    @Test
    fun aPickedPhotoIsSentOnceWithTheExplicitCreateAndOmittedOtherwise() {
        start()
        chooseAccount("张三")
        main { model.setSignSharePhoto(SignSharePhoto("image/png", byteArrayOf(1, 2, 3, 4))) }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("待提交：image/png", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        createButton().performScrollTo().performClick()
        compose.waitUntil(10_000) { count("/signshare/create") >= 1 }
        assertEquals("data:image/png;base64,AQIDBA==", bodyOf("/signshare/create").getString("face_photo"))

        main { model.resetSignShare() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("生成帮签链接").fetchSemanticsNodes().isNotEmpty() }
        main { model.setSignSharePhoto(null) }
        createButton().performScrollTo().performClick()
        compose.waitUntil(10_000) { count("/signshare/create") >= 2 }
        assertFalse(bodyOf("/signshare/create").has("face_photo"))
    }

    private companion object {
        const val shareUrl = "https://sign.vbetue.cn/api/v1/signshare/page?token=demo_share_001"
        val validCreate = 200 to """{"token":"demo_share_001","url":"/api/v1/signshare/page?token=demo_share_001",""" +
            """"expires_at":"2030-01-02T04:20:00+00:00","total":1}"""
        val waitingStatus = 200 to """{"status":"waiting","message":"","cursor":0,"total":1,"dynamic_qr":true,""" +
            """"can_retry":false,"all_done":false,"items":[{"label":"demo-student","result":null}]}"""

        fun progress(status: String, canRetry: Boolean, allDone: Boolean, result: String?): String =
            """{"status":"$status","message":"","cursor":${if (allDone) 1 else 0},"total":1,"dynamic_qr":true,""" +
                """"can_retry":$canRetry,"all_done":$allDone,""" +
                """"items":[{"label":"demo-student","result":${result ?: "null"}}]}"""
    }
}
