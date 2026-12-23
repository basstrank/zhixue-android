package asia.iceleo.study.data

import java.math.BigDecimal
import java.util.Base64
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

    @Test
    fun readsEveryReplyInOrderWithItsAuthorAndTimestamp() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""
                {"total":2,"items":[
                  {"id":"F-101","content":"收藏页打开后空白","suggestion":"希望保留浏览位置","status":"replied",
                   "reply_count":2,"replies":[
                     {"admin":"客服甲","content":"已复现收藏页空白。","created_at":"2026-12-22T08:00:00Z"},
                     {"admin":"","content":"修复已完成。\n请重新打开收藏页。","created_at":"2026-12-23T02:00:00Z"}]},
                  {"id":"F-102","content":"希望增加字号选项","status":"pending","reply_count":0,"replies":[]}
                ]}
            """.trimIndent()))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            val records = services.feedbackRecords()
            assertEquals(2, records.total)
            val replied = records.items.first()
            assertEquals("F-101", replied.id)
            assertEquals("已复现收藏页空白。", replied.replies[0].content)
            assertEquals("客服甲", replied.replies[0].author)
            assertEquals("2026-12-22T08:00:00Z", replied.replies[0].createdAt)
            assertEquals("修复已完成。\n请重新打开收藏页。", replied.replies[1].content)
            assertEquals("", replied.replies[1].author)
            assertEquals(2, replied.replyCount)
            assertTrue(replied.repliesReturned)

            val pending = records.items[1]
            assertEquals("F-102", pending.id)
            assertTrue(pending.replies.isEmpty())
            assertEquals(0, pending.replyCount)
            assertTrue(pending.repliesReturned)
            assertEquals("/api/v1/feedback?limit=50", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        }
    }

    @Test
    fun keepsCountOnlyRecordsWithoutInventingReplies() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"total":1,"items":[{"id":"F-101","content":"收藏页打开后空白","status":"replied","reply_count":2}]}""",
            ))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            val record = services.feedbackRecords().items.single()
            assertTrue(record.replies.isEmpty())
            assertEquals(2, record.replyCount)
            // The reply array never arrived, which the screen has to report instead of showing "no reply".
            assertFalse(record.repliesReturned)
        }
    }

    @Test
    fun keepsBlankReplyBodiesSoTheScreenCanReportThem() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"total":1,"items":[{"id":"F-101","status":"replied","reply_count":2,"replies":[
                   {"admin":"客服甲","content":"   "},{"admin":"客服乙"},{"admin":"客服丙","content":null}]}]}""",
            ))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            val record = services.feedbackRecords().items.single()
            assertEquals(3, record.replies.size)
            assertTrue(record.replies.all { it.content.isBlank() })
            assertEquals(2, record.replyCount)
            assertTrue(record.repliesReturned)
        }
    }

    @Test
    fun fallsBackToTheReplyArrayLengthWhenTheCountIsMissingOrNotANumber() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"total":3,"items":[
                   {"id":"F-1","replies":[{"content":"甲"},{"content":"乙"}]},
                   {"id":"F-2","reply_count":"3","replies":[{"content":"甲"}]},
                   {"id":"F-3","reply_count":-4,"replies":[{"content":"甲"}]}]}""",
            ))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            val records = services.feedbackRecords().items
            assertEquals(2, records[0].replyCount)
            assertEquals(3, records[1].replyCount)
            assertEquals(0, records[2].replyCount)
        }
    }

    @Test
    fun treatsARepliesFieldOfTheWrongTypeAsNotReturned() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"total":2,"items":[{"id":"F-1","reply_count":1,"replies":{"content":"甲"}},
                   {"id":"F-2","reply_count":1,"replies":null}]}""",
            ))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            val records = services.feedbackRecords().items
            assertTrue(records.all { it.replies.isEmpty() })
            assertTrue(records.all { !it.repliesReturned })
            assertEquals(listOf(1, 1), records.map { it.replyCount })
        }
    }

    @Test
    fun skipsInvalidReplyEntriesWithoutLosingTheRestOfTheHistory() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"total":2,"items":[
                   {"id":"F-1","reply_count":2,"replies":[null,{"content":"已处理"},"无效项"]},
                   {"id":"F-2","reply_count":1,"replies":[{"content":"另一条回复"}]}]}""",
            ))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")
            val records = services.feedbackRecords()
            assertEquals(2, records.total)
            assertEquals(listOf("已处理", "另一条回复"), records.items.map { it.replies.single().content })
            assertEquals(2, records.items.first().replyCount)
        }
    }

    @Test
    fun keepsRepliesOnRewardedRecordsEvenWhenTheCountIsZero() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"total":1,"items":[{"id":"F-101","content":"收藏页打开后空白","status":"rewarded",
                   "reward_points":"5","reply_count":0,"replies":[{"admin":"","content":"已修复并奖赏。"}]}]}""",
            ))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            val record = services.feedbackRecords().items.single()
            assertEquals("已修复并奖赏。", record.replies.single().content)
            assertEquals(0, record.replyCount)
            assertEquals(0, record.rewardPoints!!.compareTo(BigDecimal("5")))
        }
    }

    @Test
    fun readsScreenshotsAndValidRepliesFromTheAuthenticatedDetailEndpoint() = runBlocking {
        MockWebServer().use { server ->
            val image = Base64.getEncoder().encodeToString(ByteArray(FEEDBACK_MAX_IMAGE_BYTES))
            server.enqueue(MockResponse().setBody(
                """{"id":19,"images":[null,"data:image/png;base64,$image"],"replies":[
                   {"admin":"客服","content":"已收到。","created_at":"2026-12-23T16:20:00+08:00"},
                   null,{"content":"已经修复。\n请再试一次。"}]}""",
            ))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            val detail = services.feedbackDetails(19)
            val replies = detail.replies
            assertEquals(listOf("data:image/png;base64,$image"), detail.images)
            assertEquals(2, replies.size)
            assertEquals(FeedbackReply("客服", "已收到。", "2026-12-23T16:20:00+08:00"), replies[0])
            assertEquals("已经修复。\n请再试一次。", replies[1].content)
            val request = server.takeRequest(2, TimeUnit.SECONDS)
            assertEquals("GET", request?.method)
            assertEquals("/api/v1/feedback/19", request?.path)
            assertEquals("Bearer test-session", request?.getHeader("Authorization"))
        }
    }

    @Test
    fun rejectsDetailsFromADifferentFeedbackRecord() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"id":20,"replies":[{"content":"不属于此记录"}]}"""))
            val services = AccountServicesApi(StudyApi(server.url("/api/v1").toString()), "test-session")

            val failure = assertThrows(StudyApiException::class.java) {
                runBlocking { services.feedbackDetails(19) }
            }
            assertEquals(ApiProblem.INVALID_RESPONSE, failure.problem)
        }
    }
}
