package asia.iceleo.study.ui

import asia.iceleo.study.data.Announcement
import asia.iceleo.study.data.CoursePricing
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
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
        val coursePricing: LoadState<CoursePricing> = LoadState.Idle,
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
        val taskReview: CourseTaskReview? = null,
        /** Last task id the server confirmed per course, kept apart from the current attempt state. */
        val confirmedTaskIds: Map<CourseTaskKey, String> = emptyMap(),
        val receiptsError: String? = null,
    ) : SessionState
}

internal data class CourseTaskKey(val page: LearningPage, val courseKey: String)

internal fun SessionState.SignedIn.platformCourseId(key: CourseTaskKey): String? =
    if (key.page.platform == LearningPlatform.ICVE) {
        learning.course(key.page.platform, key.courseKey)?.icveCourse?.courseId
    } else key.courseKey

internal fun SessionState.SignedIn.hasActiveCourseTask(key: CourseTaskKey): Boolean {
    val id = platformCourseId(key) ?: return false
    val group = dashboardTasks.entries.firstOrNull { it.key.page == key.page.page }?.value
    return (group as? LoadState.Ready)?.value.orEmpty().any {
        !it.status.terminal && (it.coversCourse(id) || it.id != null && it.id == confirmedTaskIds[key])
    }
}

internal data class CourseTaskReview(
    val key: CourseTaskKey,
    val courseId: String,
    val previousId: String?,
    val records: LoadState<List<DashboardTask>> = LoadState.Loading,
) {
    private val matches = (records as? LoadState.Ready)?.value.orEmpty().filter {
        it.source.page == key.page.page && it.coversCourse(courseId)
    }
    val canDismiss = records is LoadState.Ready && matches.none { !it.status.terminal }
    val candidates = matches.mapNotNull { it.id }.filterNot { it == previousId }.toSet()
}
