package asia.iceleo.study.ui

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.StudySession
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedbackScreenTest {
    @get:Rule val compose = createComposeRule()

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
}
