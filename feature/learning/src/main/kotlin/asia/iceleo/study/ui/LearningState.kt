package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceResult
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.LearningAccount
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform

data class LearningState(
    val catalogs: Map<LearningPlatform, LoadState<List<CourseEntry>>> = emptyMap(),
    val chaoxingAttendance: LoadState<List<AttendanceEntry>> = LoadState.Idle,
    val detail: CourseDetail? = null,
    val login: PlatformLogin? = null,
    val cachedCatalogs: Map<LearningPlatform, Long> = emptyMap(),
    val chaoxingPendingAttendance: LoadState<List<AttendanceEntry>> = LoadState.Idle,
    val attendanceSubmission: AttendanceSubmission? = null,
    val chaoxingChatAttendance: LoadState<List<AttendanceEntry>> = LoadState.Idle,
    /**
     * Submissions that are still in flight or whose outcome the platform has not confirmed, keyed by
     * session page, course and activity. Keeping them per activity means submitting B does not
     * release A, and an unrelated refresh cannot erase an unresolved write.
     */
    val pendingAttendance: Map<AttendanceKey, AttendanceSubmission> = emptyMap(),
    /** Independent state of the single-account sign share round; never persisted. */
    val signShare: SignShareState = SignShareState(),
    val icveAttendance: LoadState<Map<CourseEntry, List<AttendanceEntry>>> = LoadState.Idle,
    val accountChecks: Map<LearningAccount, LoadState<Unit>> = emptyMap(),
) {
    fun catalog(platform: LearningPlatform): LoadState<List<CourseEntry>> =
        catalogs[platform] ?: LoadState.Idle

    fun service(page: LearningPage): LoadState<*> =
        if (page == LearningPage.CHAOXING_ATTENDANCE) {
            chaoxingPendingAttendance.takeIf { (it as? LoadState.Failed)?.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED }
                ?: chaoxingAttendance
        } else catalog(page.platform)

    fun course(platform: LearningPlatform, key: String): CourseEntry? =
        (catalog(platform) as? LoadState.Ready)?.value?.firstOrNull { it.detailKey == key }

    fun loginFor(platform: LearningPlatform): LoadState<PlatformLoginResult> =
        login?.takeIf { it.platform == platform }?.state ?: LoadState.Idle

    /** True while [target] has an in-flight or unconfirmed submission that must not be repeated. */
    fun blocksAttendance(target: AttendanceTarget, activityKey: String? = null): Boolean =
        pendingAttendance.values.any { it.blocks(target, activityKey) }

    /** Activities whose submission outcome is still unknown and can be dismissed after review. */
    val unresolvedAttendanceTargets: Set<AttendanceTarget>
        get() = pendingAttendance.values.filter { it.unconfirmed }.mapTo(mutableSetOf()) { it.target }
}

/** Identity of one attendance activity within the current session. */
data class AttendanceKey(
    val page: LearningPage,
    val courseKey: String?,
    val target: AttendanceTarget,
    val activityKey: String? = null,
)

private val unconfirmedProblems = setOf(
    ApiProblem.NETWORK,
    ApiProblem.SERVER,
    ApiProblem.INVALID_RESPONSE,
    ApiProblem.UNCONFIRMED_WRITE,
)

data class AttendanceSubmission(
    val page: LearningPage,
    val courseKey: String?,
    val target: AttendanceTarget,
    val result: LoadState<AttendanceResult>,
    val activityKey: String? = null,
) {
    val key: AttendanceKey get() = AttendanceKey(page, courseKey, target, activityKey)

    val unconfirmed: Boolean
        get() = (result as? LoadState.Failed)?.problem in unconfirmedProblems

    fun blocks(target: AttendanceTarget, activityKey: String? = null): Boolean =
        this.target == target &&
            (activityKey == null || this.activityKey == null || this.activityKey == activityKey) &&
            when (result) {
                LoadState.Loading -> true
                is LoadState.Ready -> result.value.signed
                is LoadState.Failed -> unconfirmed
                else -> false
            }

    /** True when [entry] proves that this submission already took effect. */
    fun resolvedBy(entry: AttendanceEntry): Boolean {
        if (entry.status != AttendanceStatus.SIGNED) return false
        if (activityKey != null && entry.activityKey != null) return activityKey == entry.activityKey
        return entry.target != null && entry.target == target
    }
}

/**
 * Clears submissions that the platform now reports as signed.
 *
 * A refresh that still lists an activity as open does not prove that an unconfirmed submission
 * failed: the activity list can lag behind the platform records. Such a result stays visible, and
 * keeps blocking resubmission, until the platform confirms it or the user dismisses it explicitly.
 * Signed entries may expose no submit target, so the activity key identifies them. [chat] narrows
 * the check to the Chaoxing group-chat list (true) or the course/class list (false); both lists
 * can carry an activity key, and only the list the submission came from may resolve it.
 */
fun LearningState.reconcileAttendance(
    entries: List<AttendanceEntry>?,
    page: LearningPage,
    courseKey: String?,
    chat: Boolean? = null,
): LearningState {
    if (entries.isNullOrEmpty()) return this
    val signed = entries.filter { it.status == AttendanceStatus.SIGNED }
    if (signed.isEmpty()) return this
    val scoped = { submission: AttendanceSubmission ->
        submission.page == page && submission.courseKey == courseKey &&
            (chat == null || ((submission.target as? AttendanceTarget.Chaoxing)?.chat != null) == chat) &&
            signed.any(submission::resolvedBy)
    }
    val remaining = pendingAttendance.filterValues { !scoped(it) }
    val banner = attendanceSubmission?.takeIf { !scoped(it) }
    return if (remaining.size == pendingAttendance.size && banner === attendanceSubmission) this
    else copy(pendingAttendance = remaining, attendanceSubmission = banner)
}

sealed interface PlatformLoginResult {
    data object Authorized : PlatformLoginResult
    data class ScanCode(val image: ByteArray, val scanned: Boolean) : PlatformLoginResult
}

data class PlatformLogin(val platform: LearningPlatform, val state: LoadState<PlatformLoginResult>)

data class CourseDetail(
    val page: LearningPage,
    val courseKey: String,
    val content: LoadState<CourseContent>,
)
