package asia.iceleo.study.ui

import asia.iceleo.study.data.Announcement
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.StudySession

internal sealed interface SessionState {
    data object Preparing : SessionState

    data class SignedOut(
        val email: String = "",
        val busy: Boolean = false,
        val message: String? = null,
    ) : SessionState

    data class SignedIn(
        val email: String,
        val session: StudySession,
        val balance: LoadState<String> = LoadState.Loading,
        val announcements: LoadState<List<Announcement>> = LoadState.Idle,
        val wallet: WalletHistory = WalletHistory(),
        val learning: LearningState = LearningState(),
        val sessionSaved: Boolean = true,
        val dashboardTasks: Map<DashboardTaskSource, LoadState<List<DashboardTask>>> = emptyMap(),
        /** True while the dashboard task list is being refreshed; loaded groups stay visible. */
        val dashboardRefreshing: Boolean = false,
        val recharge: RechargeState = RechargeState(),
        val taskLogs: TaskLogs? = null,
        val courseTaskStop: CourseTaskStop? = null,
        val courseTaskReceipts: Map<CourseTaskKey, LoadState<String>> = emptyMap(),
        /** Last task id the server confirmed per course, kept apart from the current attempt state. */
        val confirmedTaskIds: Map<CourseTaskKey, String> = emptyMap(),
        val receiptsError: String? = null,
    ) : SessionState
}

internal data class CourseTaskKey(val page: LearningPage, val courseKey: String)
