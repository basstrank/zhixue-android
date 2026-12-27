package asia.iceleo.study.widget

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySessionStore
import asia.iceleo.study.ui.LoadState
import asia.iceleo.study.ui.TodayAttendance
import asia.iceleo.study.ui.todaySummary
import java.time.ZonedDateTime
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Invalidate outstanding widget reads before logout or a newer foreground result. */
internal class WidgetSync(
    private val sessions: StudySessionStore,
    private val api: StudyApi,
    private val installed: () -> Boolean,
    private val show: (WidgetState) -> Unit,
) {
    private var revision = 0L
    private var owner: String? = null

    @Synchronized
    fun activate(id: String?) {
        revision++
        owner = id.orEmpty()
        show(if (id == null) WidgetState.SignedOut else WidgetState.Loading)
    }

    @Synchronized
    fun dashboard(
        id: String,
        tasks: Map<DashboardTaskSource, LoadState<List<DashboardTask>>>,
        attendance: TodayAttendance,
    ) {
        if (id != owner || !installed()) return
        revision++
        show(summary(tasks, attendance))
    }

    private fun summary(
        tasks: Map<DashboardTaskSource, LoadState<List<DashboardTask>>>,
        attendance: TodayAttendance,
    ): WidgetState {
        if (tasks.values.none { it is LoadState.Ready } &&
            attendance.classes !is LoadState.Ready && attendance.chats !is LoadState.Ready &&
            attendance.icve !is LoadState.Ready
        ) return WidgetState.Failed
        val now = ZonedDateTime.now()
        return WidgetState.Ready(todaySummary(tasks, attendance, now), now)
    }

    suspend fun refresh() {
        if (!installed()) return
        val ticket = synchronized(this) { ++revision }
        val saved = sessions.load()?.session
        val session = synchronized(this) {
            if (ticket != revision) return
            if (saved == null || owner != null && owner != saved.localId) {
                show(WidgetState.SignedOut)
                return
            }
            owner = saved.localId
            show(WidgetState.Loading)
            saved
        }
        val token = session.accessToken
        val result = try {
            coroutineScope {
                val groups = DashboardTaskSource.entries.associateWith { source ->
                    async { read { api.dashboardTasks(token, source) } }
                }
                val classes = async { read { api.chaoxingPendingAttendance(token) } }
                val chats = async { read { api.chaoxingChatAttendance(token) } }
                // ICVE requires a request per course. Keep that sync explicitly user initiated.
                summary(groups.mapValues { it.value.await() }, TodayAttendance(classes.await(), chats.await(), LoadState.Idle))
            }
        } catch (_: StudyApiException) {
            WidgetState.SignedOut
        }
        currentCoroutineContext().ensureActive()
        val sameSession = sessions.load()?.session?.localId == session.localId
        synchronized(this) {
            if (ticket == revision) show(if (sameSession) result else WidgetState.SignedOut)
        }
    }

    private suspend fun <T> read(block: suspend () -> T): LoadState<T> = try {
        LoadState.Ready(block())
    } catch (error: StudyApiException) {
        if (error.problem == ApiProblem.SESSION_EXPIRED) throw error
        LoadState.Failed(error.message, error.problem)
    }
}
