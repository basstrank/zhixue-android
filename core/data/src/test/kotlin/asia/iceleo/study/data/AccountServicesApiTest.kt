package asia.iceleo.study.data

import java.math.BigDecimal
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountServicesApiTest {
    @Test
    fun loadsOwnOrdersEvenWhenShopIsClosed() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"enabled":false,"platforms":[]}"""))
            server.enqueue(MockResponse().setBody("""{"items":[{"order_no":"S123","platform_name":"闪动校园","km":"2","amount":"80.00","status":"任务失败","fail_reason":"账号错误","created_at":"2026-11-01T12:30:00Z"}]}"""))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            assertFalse(services.shopConfig().enabled)
            val order = services.shopOrders().single()
            assertEquals("S123", order.number)
            assertEquals("任务失败", order.status)
            assertEquals("账号错误", order.failure)
            assertEquals(0, BigDecimal("80").compareTo(order.amount))
            assertEquals("/api/v1/shop/config", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            val ordersRequest = server.takeRequest(2, TimeUnit.SECONDS)
            assertEquals("/api/v1/shop/orders/mine?limit=50", ordersRequest?.path)
            assertEquals("Bearer test-session", ordersRequest?.getHeader("Authorization"))
        }
    }

    @Test
    fun usesTheServerAvailabilityFlagAndShowsEnabledPlatforms() {
        val config = readShopConfig(JSONObject("""
            {"enabled":true,"platforms":[{"id":"cx","name":"闪动校园","enabled":true},
            {"id":"other","name":"停用平台","enabled":false}]}
        """))

        assertTrue(config.enabled)
        assertEquals(listOf("闪动校园"), config.platforms)
    }

    @Test
    fun buildsShareableFirstPartyInviteLinkAndReadsRewardStates() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"invite_code":"ab&next=example"}"""))
            server.enqueue(MockResponse().setBody("""{"overview":{"invited":2,"taskDone":1,"rewarded":1},"list":[{"username":"好友","taskDone":true,"rewarded":true,"rewardPoints":"10"}],"truncated":true}"""))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            assertEquals("https://study.iceleo.asia/register?invite=ab%26next%3Dexample", services.inviteLink())
            val records = services.inviteRecords()
            assertEquals(2, records.invited)
            assertEquals(1, records.completed)
            assertEquals(1, records.rewarded)
            assertTrue(records.truncated)
            assertEquals("10", records.people.single().rewardPoints)
            assertEquals("/api/v1/invite/info", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertEquals("/api/v1/invite/invitees", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        }
    }

    @Test
    fun submitsFeedbackAsJsonWithDataUrlImages() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"status":true}"""))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            services.submitFeedback("  提交失败  ", "  ", listOf(StudyUpload("capture.png", "image/png", byteArrayOf(0, 1, 2))))

            val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            val body = JSONObject(request.body.readUtf8())
            assertEquals("POST", request.method)
            assertEquals("/api/v1/feedback", request.path)
            assertEquals("提交失败", body.getString("content"))
            assertTrue(body.isNull("suggestion"))
            assertEquals("data:image/png;base64,AAEC", body.getJSONArray("images").getString(0))
        }
    }

    @Test
    fun reportsSentBodyBeforeServerConfirmation() = runBlocking {
        MockWebServer().use { server ->
            val bodySent = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (bodySent.await(3, TimeUnit.SECONDS)) {
                        MockResponse().setBody("""{"success":true}""")
                    } else {
                        MockResponse().setResponseCode(500)
                    }
            }
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            services.submitFeedback("测试", "", emptyList(), onRequestBodySent = bodySent::countDown)

            val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("POST", request.method)
            assertEquals("测试", JSONObject(request.body.readUtf8()).getString("content"))
        }
    }

    @Test
    fun lostFeedbackResponseLeavesResultUnconfirmedWithoutReplayingPost() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")
            val sentCount = AtomicInteger()

            val failure = assertThrows(StudyApiException::class.java) {
                runBlocking {
                    services.submitFeedback("测试", "保留建议", emptyList(), onRequestBodySent = { sentCount.incrementAndGet() })
                }
            }

            // The body reached the server before the connection dropped, so this is not a plain
            // network failure: the result is unknown and must be reviewed instead of replayed.
            assertEquals(ApiProblem.UNCONFIRMED_WRITE, failure.problem)
            assertEquals(1, sentCount.get())
            assertEquals(1, server.requestCount)
            assertEquals("/api/v1/feedback", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        }
    }

    @Test
    fun readsHistoryWithAnInlineScreenshotAtTheUploadLimit() = runBlocking {
        MockWebServer().use { server ->
            val snapshot = StudyUpload("capture.png", "image/png", ByteArray(FEEDBACK_MAX_IMAGE_BYTES))
            val image = "data:image/png;base64,${snapshot.base64()}"
            server.enqueue(MockResponse().setBody("""{"total":1,"items":[{"id":"F123","images":["$image"],"replies":[{"content":"已处理"}]}]}"""))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            val feedback = services.feedbackRecords().items.single()
            assertEquals(image.length, feedback.images.single().length)
            assertEquals("已处理", feedback.replies.single().content)
            assertEquals("/api/v1/feedback?limit=50", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        }
    }

    @Test
    fun submissionDoesNotConfirmSuccessWithoutAFeedbackResult() = runBlocking {
        MockWebServer().use { server ->
            for (payload in listOf("", "false", "[]", "{}")) {
                server.enqueue(MockResponse().setBody(payload))
            }
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            repeat(4) {
                val failure = assertThrows(StudyApiException::class.java) {
                    runBlocking { services.submitFeedback("测试", "", emptyList()) }
                }
                assertEquals(ApiProblem.INVALID_RESPONSE, failure.problem)
            }
        }
    }

    @Test
    fun messageOnlyFeedbackErrorDoesNotConfirmOrReplaySubmission() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"message":"反馈提交失败"}"""))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            val failure = assertThrows(StudyApiException::class.java) {
                runBlocking { services.submitFeedback("测试", "", emptyList()) }
            }

            assertEquals(ApiProblem.INVALID_RESPONSE, failure.problem)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun acceptsAFeedbackReceiptWithoutABooleanStatus() = runBlocking {
        MockWebServer().use { server ->
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            for (receipt in listOf("""{"id":123}""", """{"id":"F123"}""")) {
                server.enqueue(MockResponse().setBody(receipt))
                services.submitFeedback("测试", "", emptyList())
                assertEquals("POST", server.takeRequest(2, TimeUnit.SECONDS)?.method)
            }
        }
    }

    @Test
    fun rejectsOversizedOrUnsupportedFeedbackAttachmentsBeforeSending() {
        MockWebServer().use { server ->
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")
            val oversized = StudyUpload("capture.png", "image/png", ByteArray(2 * 1024 * 1024 + 1))
            val unsupported = StudyUpload("capture.gif", "image/gif", byteArrayOf(1))
            val png = StudyUpload("capture.png", "image/png", byteArrayOf(1))

            for (images in listOf(listOf(oversized), listOf(unsupported), List(4) { png })) {
                assertThrows(StudyApiException::class.java) {
                    runBlocking { services.submitFeedback("测试", "", images) }
                }
            }
            assertEquals(0, server.requestCount)
        }
    }
}
