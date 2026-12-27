package asia.iceleo.study.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.R
import asia.iceleo.study.data.SavedStudySession
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.StudySessionStore
import asia.iceleo.study.widget.TodayWidget
import asia.iceleo.study.widget.WidgetDisplay
import asia.iceleo.study.widget.WidgetState
import asia.iceleo.study.widget.WidgetSync
import asia.iceleo.study.widget.WidgetTarget
import java.net.HttpURLConnection
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TodayWidgetTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = object : StudySessionStore {
        var saved: SavedStudySession? = SavedStudySession("sample@example.org", StudySession("fixture", null))
        var loads = 0
        var afterLoad: (Int) -> Unit = {}
        override suspend fun load(): SavedStudySession? {
            afterLoad(++loads)
            return saved
        }
        override suspend fun save(value: SavedStudySession) = true
        override suspend fun clear() = true
    }
    private val history = mutableListOf<WidgetState>()
    private val paths = ConcurrentLinkedQueue<String>()
    private var installed = true
    private var status = 200
    private var partial = false
    private val api = StudyApi(networkAvailable = { false }, openConnection = { url ->
        val path = url.path.removePrefix("/api/v1")
        paths.add(path)
        val code = if (partial && path == "/icve/tasks") 503 else status
        val today = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant()
        val body = when {
            code == 401 -> """{"code":"AUTH_TOKEN_EXPIRED"}"""
            code != 200 -> "{}"
            path == "/course/tasks" -> """[
                {"id":"1","course_name":"私密课程","status":"completed","updated_at":"$today"},
                {"id":"2","course_name":"私密课程","status":"running","course_id":"abc"}]"""
            path == "/chaoxing/tasks" -> """{"data":[{"courseName":"点名","activeId":"1","type":"normal","courseId":"a"}]}"""
            path == "/chaoxing/chat-activities" -> """{"data":[]}"""
            else -> "[]"
        }
        object : HttpURLConnection(url) {
            override fun getResponseCode(): Int {
                check(requestMethod == "GET")
                return code
            }
            override fun getInputStream() = body.byteInputStream()
            override fun getErrorStream() = body.byteInputStream()
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
        }
    })
    private val sync = WidgetSync(store, api, { installed }, { history.add(it) })

    @Test fun providerRegisteredAndOnlyKnownTargetsAccepted() {
        val expected = ComponentName(context, TodayWidget::class.java)
        val provider = AppWidgetManager.getInstance(context).installedProviders.single { it.provider == expected }
        assertEquals(1_800_000, provider.updatePeriodMillis)
        assertEquals(R.layout.today_widget, provider.initialLayout)
        assertNull(WidgetTarget.from(Intent("unknown")))
        for (target in WidgetTarget.entries) assertEquals(target, WidgetTarget.from(Intent(target.action)))
    }

    @Test fun remoteViewsApplyAndClearEveryNumberOnLogout() {
        val display = WidgetDisplay(context)
        val state = WidgetState.Ready(TodaySummary("2", "3+", "1", null, true), ZonedDateTime.now())
        instrumentation.runOnMainSync {
            val root = display.views(state).apply(context, FrameLayout(context))
            fun label(id: Int) = root.findViewById<TextView>(id).text.toString()
            assertEquals("2", label(R.id.widget_completed))
            assertEquals("3+", label(R.id.widget_courses))
            assertEquals("1", label(R.id.widget_pending))
            assertEquals("部分数据未获取", label(R.id.widget_status))
            for (id in listOf(R.id.widget_completed_target, R.id.widget_courses_target, R.id.widget_pending_target,
                R.id.widget_root, R.id.widget_refresh)) assertTrue(root.findViewById<View>(id).hasOnClickListeners())
            display.views(WidgetState.SignedOut).reapply(context, root)
            for (id in listOf(R.id.widget_completed, R.id.widget_courses, R.id.widget_pending)) assertEquals("—", label(id))
            assertEquals("点击登录知学", label(R.id.widget_status))
            assertEquals("", label(R.id.widget_updated))
        }
    }

    @Test fun refreshIsReadOnlyAndDoesNotSchedulePerCourseLookups() = runBlocking {
        sync.refresh()
        assertEquals(6, paths.size)
        assertFalse(paths.contains("/icve/courses"))
        assertEquals(TodaySummary("1", "1", "1", null, false), (history.last() as WidgetState.Ready).summary)
        partial = true
        sync.refresh()
        assertEquals(TodaySummary("1+", "1+", "1", null, true), (history.last() as WidgetState.Ready).summary)
    }

    @Test fun failureRetryAndExpiredSessionReplacePreviousValues() = runBlocking {
        status = 503
        sync.refresh()
        assertEquals(WidgetState.Failed, history.last())
        status = 200
        sync.refresh()
        assertTrue(history.last() is WidgetState.Ready)
        status = 401
        sync.refresh()
        assertEquals(WidgetState.SignedOut, history.last())
    }

    @Test fun removedWidgetAndSignedOutWidgetDoNotReadTheNetwork() = runBlocking {
        installed = false
        sync.refresh()
        assertEquals(0, store.loads)
        installed = true
        store.saved = null
        sync.refresh()
        assertEquals(WidgetState.SignedOut, history.single())
        assertTrue(paths.isEmpty())
    }

    @Test fun logoutDuringNetworkReadDiscardsLateResult() = runBlocking {
        store.afterLoad = { if (it == 2) sync.activate(null) }
        sync.refresh()
        assertEquals(listOf(WidgetState.Loading, WidgetState.SignedOut), history)
    }

    @Test fun switchedSessionCannotReceiveOldSummary() = runBlocking {
        store.afterLoad = {
            if (it == 2) store.saved = SavedStudySession("second@example.org", StudySession("second", null))
        }
        sync.refresh()
        assertEquals(WidgetState.SignedOut, history.last())
    }
}
