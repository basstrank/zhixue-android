package asia.iceleo.study.ui

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.StudySession
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val REPLY_UNAVAILABLE = "回复正文暂不可用，可刷新反馈记录重试"

private data class FixtureResponse(val status: Int = 200, val body: String)

/**
 * Serves the feedback history from a fixed script and records every request, so a test can prove
 * what the screen received and that a refresh never turns into a second submission.
 */
private class FeedbackFixture(
    private val responses: List<FixtureResponse>,
    private val details: Map<Long, List<FixtureResponse>> = emptyMap(),
) {
    private val served = AtomicInteger()
    private val detailsServed = ConcurrentHashMap<Long, AtomicInteger>()
    val requests = CopyOnWriteArrayList<String>()
    val api = StudyApi(openConnection = { url -> connection(url) })

    private fun connection(url: URL) = object : HttpURLConnection(url) {
        private var response = FixtureResponse(body = """{"enabled":false}""")

        override fun getResponseCode(): Int {
            requests += "$requestMethod ${url.path}"
            response = when {
                requestMethod == "POST" -> FixtureResponse(body = """{"id":"feedback-fixture-receipt"}""")
                url.path == "/api/v1/feedback" -> responses[served.getAndIncrement().coerceAtMost(responses.lastIndex)]
                url.path.startsWith("/api/v1/feedback/") -> detailResponse(url.path.substringAfterLast('/').toLong())
                else -> response
            }
            return response.status
        }

        override fun getInputStream(): InputStream = response.body.byteInputStream()

        override fun getOutputStream() = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
    }

    private fun detailResponse(id: Long): FixtureResponse {
        val script = details[id] ?: return FixtureResponse(status = 404, body = "")
        val index = detailsServed.computeIfAbsent(id) { AtomicInteger() }.getAndIncrement()
        return script[index.coerceAtMost(script.lastIndex)]
    }

    fun feedbackGets(): Int = requests.count { it == "GET /api/v1/feedback" }
    fun detailGets(id: Long): Int = requests.count { it == "GET /api/v1/feedback/$id" }
}

private fun historyJson(vararg records: JSONObject): String =
    JSONObject().put("total", records.size).put("items", JSONArray(records.toList())).toString()

private fun record(
    id: String,
    content: String,
    status: String = "replied",
    replyCount: Int? = null,
    replies: List<JSONObject>? = null,
    suggestion: String? = null,
    imageCount: Int? = null,
): JSONObject = JSONObject().apply {
    put("id", id)
    put("content", content)
    put("status", status)
    put("created_at", "2026-12-22T08:00:00Z")
    if (suggestion != null) put("suggestion", suggestion)
    if (replyCount != null) put("reply_count", replyCount)
    if (replies != null) put("replies", JSONArray(replies))
    if (imageCount != null) put("image_count", imageCount)
}

private fun reply(admin: String, content: String, createdAt: String = "2026-12-23T02:00:00Z") =
    JSONObject().put("admin", admin).put("content", content).put("created_at", createdAt)

@RunWith(AndroidJUnit4::class)
class FeedbackScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun showFeedback(api: StudyApi, session: StudySession = StudySession("feedback-fixture", null)) {
        compose.setContent { ZhixueTheme { AccountServicesScreen(StudyPage.FEEDBACK, api, session, {}, {}) } }
    }

    private fun occurrences(text: String, substring: Boolean = false): Int =
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().size

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { occurrences(text) > 0 }
    }

    /** Saves the rendered screen so the delivery can show what the user actually sees. */
    private fun shot(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.getExternalFilesDir(null), "feedback-shots")
        directory.mkdirs()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        FileOutputStream(File(directory, "$name.png")).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test
    fun leavingTheRoutePreservesTheInFlightSubmissionAndItsReceipt() {
        val postStarted = CountDownLatch(1)
        val releaseReceipt = CountDownLatch(1)
        val posts = AtomicInteger()
        lateinit var nav: NavHostController
        val session = StudySession("feedback-fixture", null)
        val api = StudyApi(openConnection = { url ->
            object : HttpURLConnection(url) {
                override fun getResponseCode(): Int {
                    if (requestMethod == "POST") {
                        posts.incrementAndGet()
                        postStarted.countDown()
                        check(releaseReceipt.await(15, TimeUnit.SECONDS))
                    }
                    return 200
                }

                override fun getInputStream() = when {
                    requestMethod == "POST" -> """{"id":"feedback-fixture-receipt"}"""
                    url.path.endsWith("/feedback") -> """{"items":[]}"""
                    else -> """{"enabled":false}"""
                }.byteInputStream()

                override fun getOutputStream() = ByteArrayOutputStream()
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        })
        compose.setContent {
            val controller = rememberNavController()
            SideEffect { nav = controller }
            ZhixueTheme {
                NavHost(controller, startDestination = "home") {
                    composable("home") {}
                    composable("feedback") {
                        AccountServicesScreen(StudyPage.FEEDBACK, api, session, {}, {})
                    }
                }
            }
        }

        try {
            compose.runOnIdle { nav.navigate("feedback") }
            compose.onNodeWithText("问题描述（必填）").performTextInput("一条测试反馈")
            compose.onNodeWithText("提交反馈").performScrollTo().performClick()
            assertTrue(postStarted.await(5, TimeUnit.SECONDS))
            compose.runOnIdle { assertTrue(nav.popBackStack()) }
            compose.waitForIdle()
            compose.runOnIdle { nav.navigate("feedback") }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("正在等待服务端确认").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("正在等待服务端确认").assertIsNotEnabled()
            releaseReceipt.countDown()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("反馈已提交").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1, posts.get())
        } finally {
            releaseReceipt.countDown()
        }
    }

    @Test
    fun repliesAreReadableOnTheCardWithoutOpeningDetails() {
        val fixture = FeedbackFixture(listOf(FixtureResponse(body = historyJson(
            record(
                id = "F-101",
                content = "收藏页打开后空白",
                status = "replied",
                replyCount = 2,
                suggestion = "希望保留浏览位置",
                replies = listOf(
                    reply("客服甲", "已复现收藏页空白。", "2026-12-22T08:00:00Z"),
                    reply("", "修复已完成。\n请重新打开收藏页。"),
                ),
            ),
            record(id = "F-102", content = "希望增加字号选项", status = "pending", replyCount = 0, replies = emptyList()),
        ))))
        showFeedback(fixture.api)
        awaitText("修复已完成。\n请重新打开收藏页。")

        // Collapsed: both bodies are on the card, each exactly once, and nothing had to be opened.
        compose.onNodeWithText("已复现收藏页空白。").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("修复已完成。\n请重新打开收藏页。").performScrollTo().assertIsDisplayed()
        assertEquals(1, occurrences("已复现收藏页空白。"))
        assertEquals(1, occurrences("修复已完成。\n请重新打开收藏页。"))
        // Only the replied record has a reply block; the pending one must not show an empty one.
        assertEquals(1, occurrences("管理员回复"))
        // A blank author is shown as 管理员.
        assertEquals(1, occurrences("管理员"))
        assertEquals(0, occurrences(REPLY_UNAVAILABLE))
        shot("01-collapsed-reply-bodies-visible")

        compose.onAllNodesWithText("查看详情").onFirst().performScrollTo().performClick()
        compose.onNodeWithText("收起详情").performScrollTo().assertIsDisplayed()
        assertEquals(1, occurrences("已复现收藏页空白。"))
        assertEquals(1, occurrences("修复已完成。\n请重新打开收藏页。"))
        compose.onNodeWithText("想法建议").performScrollTo().assertIsDisplayed()
        shot("02-expanded-reply-bodies-still-visible")

        compose.onNodeWithText("收起详情").performScrollTo().performClick()
        compose.onNodeWithText("已复现收藏页空白。").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("修复已完成。\n请重新打开收藏页。").performScrollTo().assertIsDisplayed()
        assertEquals(1, occurrences("已复现收藏页空白。"))
        assertEquals(1, occurrences("修复已完成。\n请重新打开收藏页。"))
        assertEquals(0, occurrences(REPLY_UNAVAILABLE))
        assertEquals(1, fixture.requests.count { it.startsWith("GET /api/v1/feedback") })
        assertTrue(fixture.requests.none { it.startsWith("POST") })
    }

    @Test
    fun aLongReplyKeepsItsLineBreaksAndTheEndOfTheCardStaysReachable() {
        val longReply = (1..40).joinToString("\n") { "第 $it 行回复正文" }
        val fixture = FeedbackFixture(listOf(FixtureResponse(body = historyJson(
            record(id = "F-201", content = "长回复", replyCount = 1, replies = listOf(reply("客服", longReply))),
        ))))
        showFeedback(fixture.api)
        awaitText(longReply)

        assertEquals(1, occurrences(longReply))
        assertEquals(1, occurrences("第 40 行回复正文", substring = true))
        compose.onNodeWithText(longReply).performScrollTo().assertIsDisplayed()
        // The toggle sits below the whole reply, so reaching it proves the reply can be read to the end.
        compose.onNodeWithText("查看详情").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aCountOnlyRecordLoadsItsRepliesWhenScrolledIntoView() {
        val pending = (1..6).map {
            record(id = it.toString(), content = "此前的反馈 $it", status = "pending")
        }
        val summary = record(id = "19", content = "收藏页打开后空白", replyCount = 2)
        val detail = record(
            id = "19",
            content = "收藏页打开后空白",
            replies = listOf(reply("客服甲", "已复现收藏页空白。"), reply("", "修复已完成。")),
        ).toString()
        val fixture = FeedbackFixture(
            responses = listOf(FixtureResponse(body = historyJson(*pending.toTypedArray(), summary))),
            details = mapOf(19L to listOf(FixtureResponse(body = detail))),
        )
        showFeedback(fixture.api)
        awaitText("收藏页打开后空白")
        assertEquals(0, fixture.detailGets(19))

        compose.onNodeWithText("收藏页打开后空白").performScrollTo().assertIsDisplayed()
        awaitText("已复现收藏页空白。")
        compose.onNodeWithText("已复现收藏页空白。").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("修复已完成。").performScrollTo().assertIsDisplayed()
        assertEquals(1, occurrences("已复现收藏页空白。"))
        assertEquals(1, occurrences("修复已完成。"))
        assertEquals(0, occurrences(REPLY_UNAVAILABLE))
        assertEquals(1, fixture.feedbackGets())
        assertEquals(1, fixture.detailGets(19))
        assertTrue(fixture.requests.none { it.startsWith("POST") })
        shot("03-count-only-reply-bodies-visible")
    }

    @Test
    fun refreshingRetriesAFailedDetailAndPreservesAnAvailableReply() {
        val firstReply = reply("客服甲", "已复现收藏页空白。")
        val summary = record(id = "19", content = "收藏页打开后空白", replyCount = 2, replies = listOf(firstReply))
        val detail = record(
            id = "19",
            content = "收藏页打开后空白",
            replies = listOf(firstReply, reply("", "修复已完成。")),
        )
        val fixture = FeedbackFixture(
            responses = listOf(FixtureResponse(body = historyJson(summary))),
            details = mapOf(19L to listOf(
                FixtureResponse(status = 500, body = ""),
                FixtureResponse(body = detail.toString()),
            )),
        )
        showFeedback(fixture.api)
        awaitText("收藏页打开后空白")
        compose.onNodeWithText("收藏页打开后空白").performScrollTo()
        awaitText(REPLY_UNAVAILABLE)
        compose.onNodeWithText("已复现收藏页空白。").performScrollTo().assertIsDisplayed()
        assertEquals(0, occurrences("修复已完成。"))

        compose.onNodeWithText("刷新").performScrollTo().performClick()
        compose.onNodeWithText("收藏页打开后空白").performScrollTo()
        awaitText("修复已完成。")
        compose.onNodeWithText("修复已完成。").performScrollTo().assertIsDisplayed()
        assertEquals(0, occurrences(REPLY_UNAVAILABLE))
        assertEquals(1, occurrences("已复现收藏页空白。"))
        assertEquals(2, fixture.feedbackGets())
        assertEquals(2, fixture.detailGets(19))
        assertTrue(fixture.requests.none { it.startsWith("POST") })
    }

    @Test
    fun aBlankReplyBodyIsReportedInsteadOfShownAsAnEmptyReply() {
        val fixture = FeedbackFixture(listOf(FixtureResponse(body = historyJson(
            record(id = "F-101", content = "空白正文", replyCount = 1, replies = listOf(reply("客服甲", "   "))),
        ))))
        showFeedback(fixture.api)
        awaitText(REPLY_UNAVAILABLE)

        assertEquals(0, occurrences("管理员回复"))
        compose.onNodeWithText(REPLY_UNAVAILABLE).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun refreshingShowsANewReplyUnderTheRightRecord() {
        val before = historyJson(
            record(id = "F-101", content = "收藏页打开后空白", status = "pending", replyCount = 0, replies = emptyList()),
            record(id = "F-102", content = "希望增加字号选项", status = "pending", replyCount = 0, replies = emptyList()),
        )
        val after = historyJson(
            record(id = "F-101", content = "收藏页打开后空白", replyCount = 1, replies = listOf(reply("客服甲", "新回复正文"))),
            record(id = "F-102", content = "希望增加字号选项", status = "pending", replyCount = 0, replies = emptyList()),
        )
        val fixture = FeedbackFixture(listOf(FixtureResponse(body = before), FixtureResponse(body = after)))
        showFeedback(fixture.api)
        awaitText("收藏页打开后空白")
        assertEquals(0, occurrences("新回复正文"))
        assertEquals(0, occurrences(REPLY_UNAVAILABLE))

        compose.onNodeWithText("刷新").performScrollTo().performClick()
        awaitText("新回复正文")
        compose.onNodeWithText("新回复正文").performScrollTo().assertIsDisplayed()
        assertEquals(1, occurrences("新回复正文"))
        assertEquals(1, occurrences("管理员回复"))
        assertEquals(2, fixture.feedbackGets())
        assertTrue(fixture.requests.none { it.startsWith("POST") })
    }

    @Test
    fun returningFromTheBackgroundRefreshesTheReplyBodies() {
        val before = record(id = "19", content = "收藏页打开后空白", replyCount = 1)
        val after = record(id = "19", content = "收藏页打开后空白", replyCount = 2)
        val fixture = FeedbackFixture(
            responses = listOf(FixtureResponse(body = historyJson(before)), FixtureResponse(body = historyJson(after))),
            details = mapOf(19L to listOf(
                FixtureResponse(body = """{"id":19,"replies":[{"content":"第一条回复"}]}"""),
                FixtureResponse(body = """{"id":19,"replies":[{"content":"第一条回复"},{"content":"新增回复"}]}"""),
            )),
        )
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ZhixueTheme {
                    AccountServicesScreen(StudyPage.FEEDBACK, fixture.api, StudySession("feedback-fixture", null), {}, {})
                }
            }
        }
        compose.runOnIdle {
            owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        awaitText("收藏页打开后空白")
        compose.onNodeWithText("收藏页打开后空白").performScrollTo()
        awaitText("第一条回复")
        assertEquals(1, fixture.detailGets(19))

        compose.runOnIdle { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        compose.waitForIdle()
        compose.runOnIdle { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START) }
        awaitText("2 条回复")
        awaitText("新增回复")
        compose.onNodeWithText("新增回复").performScrollTo().assertIsDisplayed()
        assertEquals(2, fixture.detailGets(19))
    }

    @Test
    fun expandingARecordWithOnlyAnImageCountLoadsItsScreenshot() {
        val summary = record(id = "19", content = "带截图的反馈", status = "pending", imageCount = 1)
        val fixture = FeedbackFixture(
            listOf(FixtureResponse(body = historyJson(summary))),
            mapOf(19L to listOf(FixtureResponse(body = detailWithScreenshot()))),
        )
        showFeedback(fixture.api)
        awaitText("带截图的反馈")
        assertEquals(0, fixture.detailGets(19))
        compose.onNodeWithText("查看详情").performScrollTo().performClick()
        assertScreenshotDisplayed()
        assertEquals(1, fixture.detailGets(19))
    }

    @Test
    fun expandingReusesTheScreenshotFromTheReplyDetailRequest() {
        val summary = record(id = "19", content = "带回复和截图的反馈", replyCount = 1, imageCount = 1)
        val fixture = FeedbackFixture(
            listOf(FixtureResponse(body = historyJson(summary))),
            mapOf(19L to listOf(FixtureResponse(body = detailWithScreenshot(reply("客服", "已处理截图中的问题"))))),
        )
        showFeedback(fixture.api)
        awaitText("带回复和截图的反馈")
        compose.onNodeWithText("带回复和截图的反馈").performScrollTo()
        awaitText("已处理截图中的问题")
        assertEquals(1, fixture.detailGets(19))
        compose.onNodeWithText("查看详情").performScrollTo().performClick()
        assertScreenshotDisplayed()
        assertEquals(1, fixture.detailGets(19))
    }

    private fun assertScreenshotDisplayed() {
        val screenshot = compose.onNodeWithContentDescription("反馈截图 1")
        compose.waitUntil(5_000) {
            runCatching { screenshot.fetchSemanticsNode() }.isSuccess
        }
        screenshot.performScrollTo().assertIsDisplayed()
    }

    private fun detailWithScreenshot(vararg replies: JSONObject): String {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream()
        try {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, png))
        } finally {
            bitmap.recycle()
        }
        val encoded = Base64.getEncoder().encodeToString(png.toByteArray())
        return JSONObject()
            .put("id", 19)
            .put("images", JSONArray(listOf("data:image/png;base64,$encoded")))
            .put("replies", JSONArray(replies.toList()))
            .toString()
    }

    @Test
    fun aFailedRefreshKeepsTheListAndOffersARetry() {
        val good = historyJson(
            record(id = "F-101", content = "收藏页打开后空白", replyCount = 1, replies = listOf(reply("客服甲", "已有回复正文"))),
        )
        val fixture = FeedbackFixture(listOf(
            FixtureResponse(body = good),
            FixtureResponse(status = 500, body = ""),
            FixtureResponse(body = good),
        ))
        showFeedback(fixture.api)
        awaitText("已有回复正文")

        compose.onNodeWithText("刷新").performScrollTo().performClick()
        awaitText("重试")
        // The already loaded reply stays readable while the failed refresh is reported.
        compose.onNodeWithText("已有回复正文").performScrollTo().assertIsDisplayed()
        assertEquals(1, occurrences("已有回复正文"))
        assertEquals(1, occurrences("重试"))

        compose.onNodeWithText("重试").performScrollTo().performClick()
        compose.waitUntil(5_000) { occurrences("重试") == 0 }
        assertEquals(1, occurrences("已有回复正文"))
        assertEquals(0, occurrences(REPLY_UNAVAILABLE))
        assertEquals(3, fixture.feedbackGets())
        assertTrue(fixture.requests.none { it.startsWith("POST") })
    }

    @Test
    fun switchingAccountsDoesNotKeepThePreviousAccountReplies() {
        val first = historyJson(
            record(id = "F-101", content = "账号甲的反馈", replyCount = 1, replies = listOf(reply("客服甲", "账号甲的回复正文"))),
        )
        val second = historyJson(
            record(id = "F-201", content = "账号乙的反馈", replyCount = 1, replies = listOf(reply("客服乙", "账号乙的回复正文"))),
        )
        val fixture = FeedbackFixture(listOf(FixtureResponse(body = first), FixtureResponse(body = second)))
        val session = mutableStateOf(StudySession("token-a", null))
        compose.setContent {
            ZhixueTheme { AccountServicesScreen(StudyPage.FEEDBACK, fixture.api, session.value, {}, {}) }
        }
        awaitText("账号甲的回复正文")
        assertEquals(1, occurrences("账号甲的回复正文"))

        compose.runOnIdle { session.value = StudySession("token-b", null) }
        awaitText("账号乙的回复正文")
        assertEquals(1, occurrences("账号乙的回复正文"))
        assertEquals(0, occurrences("账号甲的回复正文"))
        assertEquals(0, occurrences("账号甲的反馈"))
    }
}
