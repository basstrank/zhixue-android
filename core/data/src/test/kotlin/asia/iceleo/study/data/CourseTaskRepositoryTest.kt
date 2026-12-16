package asia.iceleo.study.data

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Receipt rules for a course task creation:
 * a confirmed task id survives later failures, an unknown outcome adds a pending marker, and a
 * pending marker blocks new submissions until it is dismissed.
 */
class CourseTaskRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: CourseTaskRepository
    private lateinit var store: FakeReceipts
    private val session = StudySession("session", null, "device-1")
    private val page = LearningPage.CHAOXING_COURSES
    private val course = "81_104_207"

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
        store = FakeReceipts()
        repository = CourseTaskRepository(
            StudyApi(server.url("/api/v1").toString()),
            store,
        )
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    private suspend fun start(): String = repository.start(session, page, course, course, CourseTaskOptions())

    private suspend fun failure(): StudyApiException {
        try {
            start()
        } catch (error: StudyApiException) {
            return error
        }
        throw AssertionError("The start request was expected to fail")
    }

    @Test
    fun rejectedStartKeepsTheLastConfirmedTaskAndReleasesTheMarker() = runBlocking {
        store.confirm("device-1", page, course, "task-old")
        server.enqueue(MockResponse().setResponseCode(402).setBody("""{"detail":"r点余额不足"}"""))

        assertEquals(ApiProblem.INSUFFICIENT_POINTS, failure().problem)

        val receipt = repository.restore(session).single()
        assertEquals("task-old", receipt.taskId)
        assertFalse(receipt.pending)
    }

    @Test
    fun unknownOutcomeKeepsTheLastTaskAndMarksTheAttemptPending() = runBlocking {
        store.confirm("device-1", page, course, "task-old")
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"detail":"bad gateway"}"""))

        assertEquals(ApiProblem.COURSE_TASK_UNCONFIRMED, failure().problem)

        val receipt = repository.restore(session).single()
        assertEquals("task-old", receipt.taskId)
        assertTrue(receipt.pending)
    }

    @Test
    fun pendingAttemptBlocksAnotherSubmissionWithoutARequest() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"detail":"bad gateway"}"""))
        assertEquals(ApiProblem.COURSE_TASK_UNCONFIRMED, failure().problem)

        assertEquals(ApiProblem.COURSE_TASK_UNCONFIRMED, failure().problem)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun dismissAfterReviewReleasesTheMarkerWithoutDroppingTheTask() = runBlocking {
        store.confirm("device-1", page, course, "task-old")
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"detail":"bad gateway"}"""))
        failure()

        repository.dismiss(session, page, course)

        val receipt = repository.restore(session).single()
        assertEquals("task-old", receipt.taskId)
        assertFalse(receipt.pending)
    }

    @Test
    fun confirmedStartReplacesTheTaskAndClearsTheMarker() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"task-new"}"""))

        assertEquals("task-new", start())

        val receipt = repository.restore(session).single()
        assertEquals("task-new", receipt.taskId)
        assertFalse(receipt.pending)
    }

    @Test
    fun dismissingAnAttemptWithoutAConfirmedTaskLeavesNothingBehind() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"detail":"bad gateway"}"""))
        failure()

        repository.dismiss(session, page, course)

        assertNull(repository.restore(session).singleOrNull())
    }

    @Test
    fun aFailedConfirmationKeepsTheTaskAndBlocksAnotherStartUntilTheWriteSucceeds() = runBlocking {
        store.failConfirms = true
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"task-1"}"""))
        assertEquals("task-1", start())
        assertEquals("The id must stay visible even before it is stored", "task-1", repository.restore(session).single().taskId)

        // A second start retries the pending confirmation first; while that still fails, it must not
        // create another task, and it must not report the misleading "may not have been created".
        val blocked = failure()
        assertEquals(ApiProblem.RECEIPT_STORAGE, blocked.problem)
        assertEquals(1, server.requestCount)

        store.failConfirms = false
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"task_id":"task-2"}"""))
        assertEquals("task-2", start())
        assertEquals("task-2", repository.restore(session).single().taskId)
    }

    private class FakeReceipts : ReceiptStore {
        var failConfirms = false
        private val rows = mutableMapOf<String, CourseReceipt>()

        private fun key(owner: String, page: LearningPage, course: String) = "$owner|${page.name}|$course"

        override suspend fun list(owner: String): List<CourseReceipt> =
            rows.filterKeys { it.startsWith("$owner|") }.values.toList()

        override suspend fun reserve(owner: String, page: LearningPage, course: String): Boolean {
            val key = key(owner, page, course)
            val existing = rows[key]
            if (existing?.pending == true) return false
            rows[key] = (existing ?: CourseReceipt(page, course, null)).copy(pending = true)
            return true
        }

        override suspend fun confirm(owner: String, page: LearningPage, course: String, taskId: String) {
            if (failConfirms) throw StudyApiException(ApiProblem.RECEIPT_STORAGE)
            rows[key(owner, page, course)] = CourseReceipt(page, course, taskId, pending = false)
        }

        override suspend fun dismiss(owner: String, page: LearningPage, course: String) {
            val key = key(owner, page, course)
            val existing = rows[key] ?: return
            if (existing.taskId == null) rows.remove(key) else rows[key] = existing.copy(pending = false)
        }

        override suspend fun clear(owner: String) {
            rows.keys.filter { it.startsWith("$owner|") }.forEach { rows.remove(it) }
        }
    }
}
