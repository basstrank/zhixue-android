package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import asia.iceleo.study.data.StudyApiException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TaskDetailViewModelTest {
    private val source = DashboardTaskSource.CHAOXING
    private val running = DashboardTask(source, "task", source.title, DashboardTaskStatus.RUNNING, null, "2/4")

    @Test
    fun missingStatusStopsAfterThreeAttemptsAndManualRefreshReadsFinalLogs() = runTest {
        val logs = mutableListOf<Boolean>()
        var requests = 0
        val model = TaskDetailViewModel(source) {
            requests++
            if (requests <= 3) throw StudyApiException(ApiProblem.REJECTED, 404)
            running.copy(status = DashboardTaskStatus.COMPLETED)
        }
        val job = launch { model.observe({ logs.add(it) }, { error("Unexpected session expiry") }) }
        runCurrent()
        assertTrue(model.state.value.failure!!.message.contains("正在重试"))
        advanceTimeBy(20_000)
        assertEquals(3, requests)
        assertTrue(model.state.value.failure!!.message.contains("手动刷新"))

        model.refreshStatus()
        advanceTimeBy(20_000)
        assertEquals(4, requests)
        assertEquals(listOf(false, false, true), logs)
        assertNull(model.state.value.failure)
        job.cancelAndJoin()
    }

    @Test
    fun platformLoginRateLimitAndSessionExpirationStopPollingIndependently() = runTest {
        var signOuts = 0
        var requests = 0
        val failures = listOf(ApiProblem.PLATFORM_LOGIN_REQUIRED, ApiProblem.RATE_LIMITED, ApiProblem.SESSION_EXPIRED)
        val model = TaskDetailViewModel(source) { throw StudyApiException(failures[requests++]) }
        val job = launch { model.observe({ error("Unexpected log request") }, { signOuts++ }) }
        advanceTimeBy(15_000)
        assertEquals(1, requests)
        assertEquals(0, signOuts)
        assertEquals(ApiProblem.PLATFORM_LOGIN_REQUIRED, model.state.value.failure?.problem)
        model.refreshStatus()
        advanceTimeBy(15_000)
        assertEquals(2, requests)
        assertEquals(0, signOuts)
        assertEquals(ApiProblem.RATE_LIMITED, model.state.value.failure?.problem)
        model.refreshStatus()
        advanceTimeBy(15_000)
        assertEquals(3, requests)
        assertEquals(1, signOuts)
        job.cancelAndJoin()
    }

    @Test
    fun leavingPageCancelsPendingReadAndReopeningKeepsLastKnownState() = runTest {
        val logs = mutableListOf<Boolean>()
        var requests = 0
        var cancelled = false
        val model = TaskDetailViewModel(source) {
            requests++
            if (requests == 2) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
            running
        }
        val job = launch { model.observe({ logs.add(it) }, {}) }
        advanceTimeBy(5_001)
        job.cancelAndJoin()
        assertTrue(cancelled)
        advanceTimeBy(20_000)
        assertEquals(2, requests)
        assertEquals(running, model.state.value.task)
        val resumed = launch { model.observe({ logs.add(it) }, {}) }
        runCurrent()
        assertEquals(3, requests)
        assertEquals(listOf(false, false), logs)
        resumed.cancelAndJoin()
    }

    @Test
    fun supersededReadCannotSignOutAfterARefresh() = runTest {
        var requests = 0
        var signOuts = 0
        val model = TaskDetailViewModel(source) {
            requests++
            if (requests == 1) {
                try {
                    awaitCancellation()
                } finally {
                    throw StudyApiException(ApiProblem.SESSION_EXPIRED)
                }
            }
            running
        }
        val job = launch { model.observe({}, { signOuts++ }) }
        runCurrent()
        model.refreshStatus()
        runCurrent()
        assertEquals(2, requests)
        assertEquals(0, signOuts)
        assertEquals(running, model.state.value.task)
        job.cancelAndJoin()
    }

    @Test
    fun zhihuishuMessagesAreConsecutivelyDeduplicatedAndBounded() {
        var state = TaskDetailState()
        repeat(60) { index ->
            val status = running.copy(source = DashboardTaskSource.ZHIHUISHU, statusMessage = "消息$index")
            state = state.withStatus(status).withStatus(status)
        }
        assertEquals((10..59).map { "消息$it" }, state.messages.map { it.message })
    }

    @Test
    fun preservesCourseNameAndRendersOnlyMeasurableProgress() {
        val named = running.copy(title = "数据结构")
        val tasks = TaskDetailState(task = running).tasks(LoadState.Ready(listOf(named)))
        assertEquals(LoadState.Ready(listOf(named)), tasks)
        assertEquals(0.5f, running.progressFraction)
        assertEquals(0.25f, running.copy(progress = "课程 1/4").progressFraction)
        assertEquals(0.25f, running.copy(progress = "1/4 · 已完成课件 3").progressFraction)
        assertEquals(0.125f, running.copy(progress = "12.5%").progressFraction)
        for (value in listOf("已完成课件 3", "0/0", "3/2", "101%", "NaN%", "1", null)) {
            assertNull(running.copy(progress = value).progressFraction)
        }
    }
}
