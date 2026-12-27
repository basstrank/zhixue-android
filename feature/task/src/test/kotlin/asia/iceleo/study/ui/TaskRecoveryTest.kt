package asia.iceleo.study.ui

import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskLog
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TaskRecoveryTest {
    private val task = DashboardTask(DashboardTaskSource.ICVE, "42", "课", DashboardTaskStatus.FAILED,
        null, null, courseId = "a")
    private val error = DashboardTaskLog(null, "error", "会话已过期")

    @Test fun prefersCurrentStatusOverHistoricErrors() {
        assertEquals(TaskIssue.LOGIN, taskIssue(task, listOf(error), false))
        assertEquals(TaskIssue.FUNDS, taskIssue(task.copy(failureCode = "INSUFFICIENT_POINTS"), listOf(error), false))
        assertEquals(TaskIssue.NETWORK, taskIssue(task.copy(statusMessage = "连接超时"), listOf(error), false))
        assertEquals(TaskIssue.OTHER, taskIssue(task, listOf(error.copy(level = "info")), false))
        assertEquals(TaskIssue.LOGIN, taskIssue(null, emptyList(), true))
        assertNull(taskIssue(task.copy(status = DashboardTaskStatus.COMPLETED), listOf(error), false))
        assertEquals(TaskIssue.UNCERTAIN, taskIssue(task.copy(status = DashboardTaskStatus.AWAITING_CONFIRMATION), listOf(error), false))
    }

    @Test fun noRetryForStaleAmbiguousOrNonCourseRecords() {
        assertNotNull(retryBlock(task, emptyList()))
        assertNotNull(retryBlock(task, listOf(task.copy(status = DashboardTaskStatus.COMPLETED))))
        assertNotNull(retryBlock(task, listOf(task.copy(courseId = "b"))))
        assertNull(task.copy(courseIds = setOf("a", "b")).retryCourseId())
        assertNull(task.copy(source = DashboardTaskSource.CHAOXING_ATTENDANCE).retryCourseId())
        val batch = task.copy(id = "43", courseId = null, courseIds = setOf("a", "b"), status = DashboardTaskStatus.PAUSED)
        assertNotNull(retryBlock(task, listOf(task, batch)))
        assertNull(retryBlock(task, listOf(task, batch.copy(source = DashboardTaskSource.CHAOXING))))
    }
}
