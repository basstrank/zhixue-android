package asia.iceleo.study.notify

import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.NotificationStore
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyNotification
import asia.iceleo.study.data.StudySession
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NotificationCenterTest {
    private lateinit var server: MockWebServer
    private lateinit var center: NotificationCenter
    private val store = FakeStore()
    private val sender = FakeSender()
    private val session = StudySession("session-token", null)

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
        center = NotificationCenter(StudyApi(server.url("/api/v1").toString()), store, sender)
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    @Test
    fun aFullPageOfReadHistoryDoesNotHideOlderUnreadOrUnsupportedRows() = runBlocking {
        val first = (2L..51L).map { item(it, "task-$it", "历史课程", readAt = "2026-12-25") }
        respondList(first.drop(1) + first.first().copy(source = null))
        val unread = item(1, "task-1", "未读课程")
        respondList(listOf(unread))
        val pending = center.sync(session, "mine")
        assertEquals(listOf(unread), pending)
        assertEquals(50, center.list("mine").size)
        assertEquals(2, server.requestCount)
        server.takeRequest()
        assertEquals("/api/v1/notifications?limit=50&offset=50", server.takeRequest().path)
    }

    @Test
    fun fillingInAMissingNameDoesNotRepeatTheReminder() = runBlocking {
        val message = item(1, "task", "")
        respondList(listOf(message))
        center.sync(session, "mine")
        assertEquals(message, center.nextBanner("mine") { true })
        respond(200, """{"status":"success","data":{"accepted":true,"created":false}}""")
        respondList(listOf(item(1, "task", "课程一")))
        val report = TaskCompletion(message.source!!, "task", "课程一")
        assertTrue(center.sync(session, "mine", listOf(report)).isEmpty())
        assertEquals("课程一", center.list("mine").single().courseName)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun unavailableCourseNameReportDoesNotBlockTheInbox() = runBlocking {
        respond(404, """{"detail":"not found"}""")
        val unread = item(2, "another", "课程二")
        respondList(listOf(unread))
        val report = TaskCompletion(DashboardTaskSource.CHAOXING, "missing", "课程一")
        assertEquals(listOf(unread), center.sync(session, "mine", listOf(report)))
    }

    @Test
    fun firstSyncReturnsTheNewNotificationAndNeverReturnsItAgain() = runBlocking {
        respondList(items = listOf(item(1, "task-1", "高等数学")))

        val first = center.sync(session, "user@example.com")
        assertEquals(listOf("task-1"), first.map { it.taskId })

        // 展示过之后，同一任务不会再次提醒。
        center.markShown("user@example.com", first.single())
        respondList(items = listOf(item(1, "task-1", "高等数学")))
        assertEquals(emptyList<StudyNotification>(), center.sync(session, "user@example.com"))
    }

    @Test
    fun backgroundNotificationIsPostedOnceAndThenMarkedShown() = runBlocking {
        respondList(items = listOf(item(1, "task-1", "高等数学")))
        val pending = center.sync(session, "user@example.com")

        center.notifyInBackground("user@example.com", pending, session.localId)

        assertEquals(listOf("task-1"), sender.posted.map { it.taskId })
        respondList(items = listOf(item(1, "task-1", "高等数学")))
        assertEquals(emptyList<StudyNotification>(), center.sync(session, "user@example.com"))
    }

    @Test
    fun deniedSystemPostLeavesTheUnreadMessageForTheForeground() = runBlocking {
        val owner = "user@example.com"
        val message = item(1, "task-1", "高等数学")
        sender.enabled = false
        respondList(listOf(message))
        center.notifyInBackground(owner, center.sync(session, owner), session.localId)
        assertTrue(sender.posted.isEmpty())
        assertEquals(listOf(message), store.unshown(owner))
        assertEquals(1, center.unreadCount(owner))
    }

    @Test
    fun foregroundAndWorkerCannotBothPresentTheSameMessage() = runBlocking {
        val owner = "user@example.com"
        val message = item(1, "task-1", "高等数学")
        respondList(listOf(message))
        val pending = center.sync(session, owner)
        assertEquals(null, center.nextBanner(owner) { false })
        center.notifyInBackground(owner, pending, session.localId) { false }
        assertEquals(message, center.nextBanner(owner) { true })
        center.notifyInBackground(owner, pending, session.localId)
        assertTrue(sender.posted.isEmpty())
        assertEquals(null, center.nextBanner(owner) { true })
    }

    @Test
    fun failedPostDoesNotConsumeTheMessageWhenPermissionChangesDuringDelivery() = runBlocking {
        val owner = "user@example.com"
        val message = item(1, "task-1", "高等数学")
        respondList(listOf(message))
        val pending = center.sync(session, owner)
        center.notifyInBackground(owner, pending, session.localId) {
            sender.enabled = false
            true
        }
        assertTrue(sender.posted.isEmpty())
        assertEquals(message, center.nextBanner(owner) { true })
    }

    @Test
    fun alreadyReadMessagesAreKeptInHistoryWithoutANewReminder() = runBlocking {
        val owner = "user@example.com"
        respondList(listOf(item(1, "task-1", "高等数学", readAt = "2026-12-25T11:00:00Z")))
        assertTrue(center.sync(session, owner).isEmpty())
        assertEquals(1, center.list(owner).size)
        assertEquals(0, center.unreadCount(owner))
    }

    @Test
    fun readingAllAlsoUpdatesCachedOlderPages() = runBlocking {
        val owner = "user@example.com"
        store.merge(owner, listOf(item(1, "old", "高等数学")))
        respond(200, """{"status":"success","data":{"updated":1}}""")
        respondList(emptyList())
        center.markAllRead(session, owner)
        assertEquals(0, center.unreadCount(owner))
    }

    @Test
    fun notificationsOfTwoAccountsNeverMix() = runBlocking {
        respondList(items = listOf(item(1, "task-1", "我的课程")))
        center.sync(session, "mine@example.com")
        respondList(items = listOf(item(2, "task-2", "别人的课程")))
        center.sync(session, "other@example.com")

        assertEquals(listOf("我的课程"), center.list("mine@example.com").map { it.courseName })
        assertEquals(listOf("别人的课程"), center.list("other@example.com").map { it.courseName })
        assertEquals(1, center.unreadCount("mine@example.com"))
        assertEquals(1, center.unreadCount("other@example.com"))
    }

    @Test
    fun onlyUnknownCompletedTasksAreReportedToTheServer() = runBlocking {
        respond(200, """{"status":"success","data":{"accepted":true,"created":true}}""")
        respondList(items = listOf(item(1, "task-1", "军事理论", source = DashboardTaskSource.ZHIHUISHU)))

        center.sync(
            session,
            "user@example.com",
            listOf(TaskCompletion(DashboardTaskSource.ZHIHUISHU, "task-1", "军事理论", "course-1")),
        )

        val report = server.takeRequest()
        assertEquals("/api/v1/notifications/report", report.path)
        assertEquals("/api/v1/notifications?limit=50&offset=0", server.takeRequest().path)

        // 本地已经知道这个任务，不再重复上报。
        respondList(items = listOf(item(1, "task-1", "军事理论", source = DashboardTaskSource.ZHIHUISHU)))
        center.sync(
            session,
            "user@example.com",
            listOf(TaskCompletion(DashboardTaskSource.ZHIHUISHU, "task-1", "军事理论", "course-1")),
        )
        assertEquals("/api/v1/notifications?limit=50&offset=0", server.takeRequest().path)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun markingReadKeepsTheLocalCopyInSyncWithTheServer() = runBlocking {
        respondList(items = listOf(item(1, "task-1", "高等数学")))
        center.sync(session, "user@example.com")
        assertEquals(1, center.unreadCount("user@example.com"))

        respond(200, """{"status":"success","data":{"updated":true}}""")
        respondList(items = listOf(item(1, "task-1", "高等数学", readAt = "2026-12-25T11:00:00+00:00")))

        center.markRead(session, "user@example.com", 1L)

        assertEquals(0, center.unreadCount("user@example.com"))
        assertTrue(center.list("user@example.com").single().readAt.isNotBlank())
    }

    private fun item(
        id: Long,
        taskId: String,
        courseName: String,
        readAt: String = "",
        source: DashboardTaskSource = DashboardTaskSource.CHAOXING,
    ) = StudyNotification(
        id = id,
        source = source,
        taskId = taskId,
        courseId = "81_104",
        courseName = courseName,
        title = "刷课任务已完成",
        body = "您的《$courseName》已全部学习完成，点击查看学习详情。",
        completedAt = "2026-12-25T10:00:00+00:00",
        readAt = readAt,
        createdAt = "2026-12-25T10:00:01+00:00",
    )

    private fun respondList(items: List<StudyNotification>) {
        val rows = items.joinToString(",") { notification ->
            """
            {"id":${notification.id},"source":"${notification.source?.name}","task_id":"${notification.taskId}",
             "course_id":"${notification.courseId}","course_name":"${notification.courseName}",
             "title":"${notification.title}","body":"${notification.body}",
             "completed_at":"${notification.completedAt}","read_at":"${notification.readAt}",
             "created_at":"${notification.createdAt}"}
            """.trimIndent()
        }
        val unread = items.count { it.readAt.isBlank() }
        respond(200, """{"status":"success","data":{"items":[$rows],"unread_count":$unread,"created":0}}""")
    }

    private fun respond(status: Int, body: String) {
        server.enqueue(MockResponse().setResponseCode(status).setBody(body))
    }

    private class FakeSender : SystemNotificationSender {
        val posted = mutableListOf<StudyNotification>()
        var enabled = true

        override fun canPost(): Boolean = enabled

        override fun needsPermissionRequest(): Boolean = !enabled

        override fun clear() = posted.clear()

        override fun post(notification: StudyNotification, sessionId: String): Boolean {
            if (!enabled) return false
            posted += notification
            return true
        }
    }

    /** 内存版通知存储，行为与 Room 实现一致：按账号隔离、保留已展示标记。 */
    private class FakeStore : NotificationStore {
        private val rows = mutableMapOf<String, MutableMap<String, StudyNotification>>()
        private val shown = mutableSetOf<String>()

        private fun bucket(owner: String) = rows.getOrPut(owner) { mutableMapOf() }

        private fun key(source: String, taskId: String) = "$source:$taskId"

        override suspend fun list(owner: String): List<StudyNotification> =
            bucket(owner).values.sortedByDescending { it.createdAt }

        override suspend fun unreadCount(owner: String): Int = bucket(owner).values.count { it.unread }

        override suspend fun merge(owner: String, items: List<StudyNotification>) {
            items.forEach { notification ->
                val id = key(notification.source?.name.orEmpty(), notification.taskId)
                bucket(owner)[id] = notification
            }
        }

        override suspend fun unshown(owner: String): List<StudyNotification> =
            list(owner).filter { !shown.contains("${owner}:${it.taskKey}") }

        override suspend fun markShown(owner: String, source: String, taskId: String) {
            shown += "$owner:${key(source, taskId)}"
        }

        override suspend fun markRead(owner: String, id: Long, readAt: String) {
            bucket(owner).replaceAll { _, value -> if (value.id == id) value.copy(readAt = readAt) else value }
        }

        override suspend fun markAllRead(owner: String, readAt: String) {
            bucket(owner).replaceAll { _, value -> if (value.unread) value.copy(readAt = readAt) else value }
        }

        override suspend fun clear(owner: String) {
            rows.remove(owner)
        }
    }
}
