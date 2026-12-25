package asia.iceleo.study.data

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NotificationsApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: NotificationsApi

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
        api = NotificationsApi(StudyApi(server.url("/api/v1").toString()), "session-token")
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    @Test
    fun readsTheListWithUnreadCountAndNewlyCreatedCount() = runBlocking {
        respond(
            200,
            """
            {"status":"success","data":{
              "items":[
                {"id":12,"source":"CHAOXING","task_id":"task-1","course_id":"81_104","course_name":"高等数学",
                 "title":"刷课任务已完成","body":"您的《高等数学》已全部学习完成，点击查看学习详情。",
                 "completed_at":"2026-12-25T10:00:00+00:00","read_at":"","created_at":"2026-12-25T10:00:01+00:00"},
                {"id":11,"source":"ICVE","task_id":"task-2","course_id":"","course_name":"形势与政策",
                 "title":"刷课任务已完成","body":"您的《形势与政策》已全部学习完成，点击查看学习详情。",
                 "completed_at":"2026-12-24T10:00:00+00:00","read_at":"2026-12-24T11:00:00+00:00",
                 "created_at":"2026-12-24T10:00:01+00:00"}
              ],
              "unread_count":1,
              "created":1
            }}
            """.trimIndent(),
        )

        val page = api.list()

        assertEquals(2, page.items.size)
        assertEquals(1, page.unreadCount)
        assertEquals(1, page.created)
        val first = page.items.first()
        assertEquals(12L, first.id)
        assertEquals(DashboardTaskSource.CHAOXING, first.source)
        assertEquals("task-1", first.taskId)
        assertEquals("高等数学", first.courseName)
        assertEquals("刷课任务已完成", first.title)
        assertEquals("您的《高等数学》已全部学习完成，点击查看学习详情。", first.body)
        assertTrue(first.unread)
        assertFalse(page.items[1].unread)
        assertEquals("CHAOXING:task-1", first.taskKey)
        val request = server.takeRequest()
        assertEquals("/api/v1/notifications?limit=50&offset=0", request.path)
        assertEquals("Bearer session-token", request.getHeader("Authorization"))
    }

    @Test
    fun skipsRowsThatCannotOpenATaskDetail() = runBlocking {
        respond(
            200,
            """
            {"status":"success","data":{"items":[
              {"id":1,"source":"UNKNOWN","task_id":"task-1","title":"刷课任务已完成","body":"正文"},
              {"id":2,"source":"CHAOXING","task_id":"","title":"刷课任务已完成","body":"正文"},
              {"id":3,"source":"CHAOXING","task_id":"task-3","title":"刷课任务已完成","body":"正文"}
            ],"unread_count":1,"created":0}}
            """.trimIndent(),
        )

        val page = api.list()

        assertEquals(listOf("task-3"), page.items.map { it.taskId })
    }

    @Test
    fun reportsACompletedTaskWithTheCourseName() = runBlocking {
        respond(200, """{"status":"success","data":{"accepted":true,"created":true}}""")

        assertTrue(api.report(DashboardTaskSource.ZHIHUISHU, "task-9", "军事理论", "course-1"))

        val request = server.takeRequest()
        assertEquals("/api/v1/notifications/report", request.path)
        assertEquals("POST", request.method)
        val body = JSONObject(request.body.readUtf8())
        assertEquals("ZHIHUISHU", body.getString("source"))
        assertEquals("task-9", body.getString("task_id"))
        assertEquals("军事理论", body.getString("course_name"))
        assertEquals("course-1", body.getString("course_id"))
    }

    @Test
    fun reportIsRejectedByTheServerWhenTheTaskIsNotCompleted() = runBlocking {
        respond(200, """{"status":"success","data":{"accepted":false,"created":false,"reason":"task_not_completed"}}""")

        assertFalse(api.report(DashboardTaskSource.CHAOXING, "task-9", "高等数学"))
    }

    @Test
    fun reportNeverSendsAnEmptyTaskOrCourseName() = runBlocking {
        assertFalse(api.report(DashboardTaskSource.CHAOXING, "", "高等数学"))
        assertFalse(api.report(DashboardTaskSource.CHAOXING, "task-9", " "))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun marksOneAndAllNotificationsRead() = runBlocking {
        respond(200, """{"status":"success","data":{"updated":true}}""")
        respond(200, """{"status":"success","data":{"updated":3}}""")

        assertTrue(api.markRead(12L))
        assertTrue(api.markAllRead())

        assertEquals("/api/v1/notifications/12/read", server.takeRequest().path)
        assertEquals("/api/v1/notifications/read-all", server.takeRequest().path)
    }

    @Test
    fun marksAnAlreadyReadNotificationAsNotUpdated() = runBlocking {
        respond(200, """{"status":"success","data":{"updated":false}}""")

        assertFalse(api.markRead(12L))
    }

    @Test
    fun registersAndDeletesTheReservedPushToken() = runBlocking {
        respond(200, """{"status":"success","data":{"saved":true}}""")
        respond(200, """{"status":"success","data":{"removed":true}}""")

        assertTrue(api.registerPushToken("fcm", "push-token", "pixel"))
        assertTrue(api.deletePushToken("fcm", "push-token"))

        val saved = server.takeRequest()
        assertEquals("/api/v1/notifications/push-token", saved.path)
        assertEquals("POST", saved.method)
        assertEquals("fcm", JSONObject(saved.body.readUtf8()).getString("provider"))
        val removed = server.takeRequest()
        assertEquals("DELETE", removed.method)
    }

    private fun respond(status: Int, body: String) {
        server.enqueue(MockResponse().setResponseCode(status).setBody(body))
    }
}
