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
    fun chaoxingKeepsRecordedProgressWhileTheWorkerResultIsUnconfirmed() = runBlocking {
        MockWebServer().use { server ->
            val api = StudyApi(server.url("/api/v1").toString())
            val message = "当前节点没有该任务的执行线程；可能仍由其他节点执行，实际结果待核实"
            for (state in listOf("orphaned", "unknown")) {
                server.enqueue(MockResponse().setBody(
                    """{"status":"$state","message":"$message","progress":{"completed_chapters":10,"total_chapters":129}}""",
                ))
                val task = api.chaoxingTaskStatus("fixture-session", "task-1")

                assertEquals("执行待核实", task.status.label)
                assertEquals("10/129", task.progress)
                assertEquals(message, task.statusMessage)
            }
        }
    }

    @Test
    fun readsCurrentChaoxingChapterWhenTheCompletedChapterCountHasNotChanged() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"status":"running","progress":{"completed_chapters":0,"total_chapters":3,"current_course":"测试课程","current_chapter":"第一节","video_progress":{"name":"第一节视频","current":37.4,"duration":124}}}""",
            ))
            val api = StudyApi(server.url("/api/v1").toString())

            val task = api.chaoxingTaskStatus("fixture-session", "task-1")

            assertEquals("0/3", task.progress)
            assertEquals("第一节", task.currentItem)
            assertEquals(DashboardVideoProgress("第一节视频", 37, 124), task.videoProgress)
        }
    }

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
