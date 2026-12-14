package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceResult
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseEntry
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
}

data class AttendanceSubmission(
    val page: LearningPage,
    val courseKey: String?,
    val target: AttendanceTarget,
    val result: LoadState<AttendanceResult>,
) {
    val unconfirmed: Boolean
        get() = (result as? LoadState.Failed)?.problem in
            setOf(ApiProblem.NETWORK, ApiProblem.SERVER, ApiProblem.INVALID_RESPONSE)

    fun blocks(target: AttendanceTarget): Boolean = this.target == target && when (result) {
        LoadState.Loading -> true
        is LoadState.Ready -> result.value.signed
        is LoadState.Failed -> unconfirmed
        else -> false
    }
}

/**
 * Clears a submission once the platform confirms that the activity is signed.
 *
 * A refresh that still lists the activity as open does not prove that an unconfirmed submission
 * failed: the activity list can lag behind the platform records. Such a result stays visible, and
 * keeps blocking resubmission, until the user reviews the records and dismisses it explicitly.
 */
fun LearningState.reconcileAttendance(
    pending: AttendanceSubmission?,
    entries: List<AttendanceEntry>?,
): LearningState = if (pending != null && pending == attendanceSubmission && entries?.any {
        it.target == pending.target && it.status == AttendanceStatus.SIGNED
    } == true
) copy(attendanceSubmission = null) else this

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
