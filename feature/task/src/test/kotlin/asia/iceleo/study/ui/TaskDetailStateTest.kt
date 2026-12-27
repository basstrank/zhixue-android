package asia.iceleo.study.ui

import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskDetailStateTest {
    private val source = DashboardTaskSource.CHAOXING
    private val running = DashboardTask(source, "task", source.title, DashboardTaskStatus.RUNNING, null, "2/129")

    @Test fun sparseFailureStatusRetainsOnlyMatchingListContext() {
        val listed = running.copy(status = DashboardTaskStatus.FAILED, courseId = "81", statusMessage = "登录失效")
        val failed = running.copy(status = DashboardTaskStatus.FAILED)
        val list = LoadState.Ready(listOf(listed))
        val result = (TaskDetailState(failed).tasks(list) as LoadState.Ready).value.single()
        assertEquals("81", result.courseId)
        assertEquals("登录失效", result.statusMessage)
        assertNull((TaskDetailState(running).tasks(list) as LoadState.Ready).value.single().statusMessage)
        val other = LoadState.Ready(listOf(listed.copy(source = DashboardTaskSource.ICVE)))
        assertNull((TaskDetailState(failed).tasks(other) as LoadState.Ready).value.single().courseId)
    }

    @Test
    fun stalledProgressKeepsTheLastChangeTimeSeparateFromTheLastQuery() {
        var state = TaskDetailState().withStatus(running, readAt = 1_000)
        state = state.withStatus(running, readAt = 61_000)
        state = state.withStatus(running, readAt = 121_000)

        assertEquals(121_000L, state.lastQueriedAt)
        assertEquals(1_000L, state.progressChangedAt)
        assertEquals(120_000L, state.stalledFor())
    }

    @Test
    fun freshProgressResetsTheStallWindow() {
        var state = TaskDetailState().withStatus(running, readAt = 1_000)
        state = state.withStatus(running.copy(progress = "3/129"), readAt = 90_000)

        assertEquals(90_000L, state.progressChangedAt)
        assertNull(state.stalledFor())
    }

    @Test
    fun aShortPauseIsNotReportedAsStalled() {
        val state = TaskDetailState().withStatus(running, readAt = 1_000)
            .withStatus(running, readAt = 60_000)

        assertNull("A pause below the warning threshold stays silent", state.stalledFor())
    }

    @Test
    fun terminalTasksNeverReportStalls() {
        val done = running.copy(status = DashboardTaskStatus.COMPLETED)
        var state = TaskDetailState().withStatus(done, readAt = 1_000)
        state = state.withStatus(done, readAt = 500_000)

        assertNull(state.stalledFor())
    }
}
