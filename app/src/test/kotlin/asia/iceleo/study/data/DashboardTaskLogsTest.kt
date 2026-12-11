package asia.iceleo.study.data

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class DashboardTaskLogsTest {
    @Test
    fun readsChaoxingLogsIncrementallyAndRedactsCredentials() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"data":[{"timestamp":"2026-12-10T10:00:00+08:00","level":"info","message":"任务已提交"},{"level":"error","message":"Authorization: Bearer fixture-sensitive-value"}],"cursor":9}""",
            ))
            val api = StudyApi(server.url("/api/v1").toString())

            val page = api.dashboardTaskLogs("fixture-session", DashboardTaskSource.CHAOXING, "task-1", 7)

            assertEquals(9L, page.cursor)
            assertEquals("任务已提交", page.entries.first().message)
            assertFalse(page.entries.last().message.contains("fixture-sensitive-value"))
            val request = server.takeRequest(2, TimeUnit.SECONDS)
            assertNotNull(request)
            assertEquals("/api/v1/course/logs/task-1?cursor=7", request?.path)
            assertEquals("GET", request?.method)
        }
    }

    @Test
    fun readsIcveLogsFromItsOwnResponseField() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"logs":[{"message":"等待服务器更新","level":"warning"}],"cursor":5}""",
            ))
            val api = StudyApi(server.url("/api/v1").toString())

            val page = api.dashboardTaskLogs("fixture-session", DashboardTaskSource.ICVE, "task-2", 4)

            assertEquals(5L, page.cursor)
            assertEquals("等待服务器更新", page.entries.single().message)
            assertEquals("/api/v1/icve/logs/task-2?cursor=4", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        }
    }
}
