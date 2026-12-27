package asia.iceleo.study.ui

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.CourseTaskOptions
import asia.iceleo.study.data.CourseTaskRepository
import asia.iceleo.study.data.EncryptedStudySessionStore
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.SavedStudySession
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.database.RoomReceiptStore
import asia.iceleo.study.database.StudyDatabase
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskReceiptPersistenceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val databaseName = "fixture-receipts-${UUID.randomUUID()}.db"
    private val store = EncryptedStudySessionStore(context, "fixture-task-receipt-session")
    private val key = CourseTaskKey(LearningPage.CHAOXING_COURSES, "81_104_207")
    private val session = StudySession("fixture-token", null)
    private val starts = AtomicInteger()
    private var owner: ViewModelStoreOwner? = null
    private lateinit var database: StudyDatabase
    private lateinit var repository: CourseTaskRepository
    private lateinit var model: StudyViewModel

    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun close() {
        main { owner?.viewModelStore?.clear() }
        if (::database.isInitialized) database.close()
    }

    @After
    fun cleanup() {
        close()
        context.deleteDatabase(databaseName)
        runBlocking { store.clear() }
    }

    private suspend fun awaitState(predicate: (SessionState.SignedIn) -> Boolean) =
        withTimeout(8_000) { model.state.filterIsInstance<SessionState.SignedIn>().first(predicate) }

    private suspend fun open(
        saved: StudySession? = null,
        onStart: () -> Int = { 200 },
    ): SessionState.SignedIn {
        close()
        if (saved != null) assertTrue(store.save(SavedStudySession("fixture@example.com", saved)))
        database = Room.databaseBuilder(context, StudyDatabase::class.java, databaseName).build()
        val api = StudyApi(openConnection = { url ->
            object : HttpURLConnection(url) {
                private val response by lazy {
                    when (url.path.removePrefix("/api/v1")) {
                        "/points/balance" -> 200 to """{"balance":"70"}"""
                        "/course/courses" -> 200 to """{"courses":[{"id":"81_104_207","name":"课程"}]}"""
                        "/course/chapters/81_104_207" -> 200 to """{"chapters":[]}"""
                        "/course/tasks" -> 200 to "[]"
                        "/course/start" -> {
                            val number = starts.incrementAndGet()
                            onStart() to """{"task_id":"task-$number"}"""
                        }
                        else -> error(url.path)
                    }
                }
                override fun getResponseCode() = response.first
                override fun getInputStream() = response.second.byteInputStream()
                override fun getErrorStream() = response.second.byteInputStream()
                override fun getOutputStream() = ByteArrayOutputStream()
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        })
        repository = CourseTaskRepository(api, RoomReceiptStore(database.receipts()))
        val nextOwner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        owner = nextOwner
        main {
            val factory = viewModelFactory { initializer { StudyViewModel(store, api, null, repository) } }
            model = ViewModelProvider(nextOwner, factory)[StudyViewModel::class.java]
        }
        return awaitState { true }
    }

    private suspend fun startFromCourse() {
        main { model.loadCourses(key.page.platform) }
        awaitState { it.learning.catalog(key.page.platform) is LoadState.Ready }
        main { model.loadCourseDetail(key.page, key.courseKey) }
        awaitState { it.learning.detail?.content is LoadState.Ready }
        main { model.startCourseTask(key, CourseTaskOptions()) }
    }

    @Test
    fun confirmedTasksAreIsolatedAcrossSessionsAndSignOutClearsOnlyCurrentOwner() = runBlocking {
        open(session)
        startFromCourse()
        awaitState { it.courseTaskReceipts[key] == LoadState.Ready("task-1") }
        assertEquals(LoadState.Ready("task-1"), open().courseTaskReceipts[key])

        val other = StudySession(session.accessToken, null)
        assertTrue(open(other).courseTaskReceipts.isEmpty())
        startFromCourse()
        awaitState { it.courseTaskReceipts[key] == LoadState.Ready("task-2") }
        assertEquals(LoadState.Ready("task-2"), open().courseTaskReceipts[key])
        main { model.signOut() }
        withTimeout(8_000) { model.state.filterIsInstance<SessionState.SignedOut>().first() }
        assertNull(store.load())
        assertTrue(repository.restore(other).isEmpty())
        assertEquals(LoadState.Ready("task-1"), open(session).courseTaskReceipts[key])
        assertEquals(2, starts.get())
    }

    @Test
    fun lostResponseRequiresExplicitReviewBeforeRetryAcrossRestarts() = runBlocking {
        open(session) { 503 }
        startFromCourse()
        val unconfirmed = ApiProblem.COURSE_TASK_UNCONFIRMED
        awaitState { (it.courseTaskReceipts[key] as? LoadState.Failed)?.problem == unconfirmed }
        val restored = open().courseTaskReceipts[key] as LoadState.Failed
        assertEquals(unconfirmed, restored.problem)
        startFromCourse()
        main { model.dismissCourseTaskFailure(key, ApiProblem.INSUFFICIENT_POINTS) }
        assertEquals(restored, (model.state.value as SessionState.SignedIn).courseTaskReceipts[key])
        assertEquals(1, starts.get())

        main { model.dismissCourseTaskFailure(key, unconfirmed) }
        instrumentation.waitForIdleSync()
        assertEquals(restored, open().courseTaskReceipts[key])
        main { model.reviewCourseTasks(key) }
        awaitState { it.taskReview?.records is LoadState.Ready }
        main { model.dismissCourseTaskFailure(key, unconfirmed) }
        awaitState { key !in it.courseTaskReceipts }
        assertTrue(open().courseTaskReceipts.isEmpty())
        startFromCourse()
        awaitState { it.courseTaskReceipts[key] == LoadState.Ready("task-2") }
        assertEquals(2, starts.get())
    }

    @Test
    fun interruptedStartReservesBeforeSendingAndDoesNotReplayOnRestart() = runBlocking {
        val sent = CountDownLatch(1)
        val resume = CountDownLatch(1)
        open(session) {
            sent.countDown()
            // Hold the response so the test can review the reservation while the request is in
            // flight. A late release must only slow the test down, never fail this thread.
            resume.await(10, TimeUnit.SECONDS)
            200
        }
        try {
            startFromCourse()
            assertTrue(sent.await(8, TimeUnit.SECONDS))
            val held = repository.restore(session).single()
            assertNull(held.taskId)
            assertTrue(held.pending)
            try {
                repository.start(session, key.page, key.courseKey, key.courseKey, CourseTaskOptions())
                fail("An outstanding reservation must block another submission")
            } catch (error: StudyApiException) {
                assertEquals(ApiProblem.COURSE_TASK_UNCONFIRMED, error.problem)
            }
            main { owner?.viewModelStore?.clear() }
        } finally {
            resume.countDown()
        }
        val restored = open().courseTaskReceipts[key] as LoadState.Failed
        assertEquals(ApiProblem.COURSE_TASK_UNCONFIRMED, restored.problem)
        assertEquals(1, starts.get())
    }
}
