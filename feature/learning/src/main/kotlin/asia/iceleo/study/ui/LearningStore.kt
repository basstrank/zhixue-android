package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceProof
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.LearningQrStage
import asia.iceleo.study.data.OfflineCourseCache
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.awaitLearningQrApproval
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class LearningStore(
    private val scope: CoroutineScope,
    private val api: StudyApi,
    private val session: StudySession,
    private val courseCache: OfflineCourseCache?,
    private val sessionPersistenceLock: Mutex,
    private val onSessionExpired: (StudySession) -> Unit,
    private val update: (LearningState) -> Unit,
) {
    private var state = LearningState()
    private var cancelled = false
    private val active get() = !cancelled && scope.isActive
    private val catalogRequests = mutableMapOf<LearningPlatform, Job>()
    private val invalidatedCatalogCaches = mutableSetOf<LearningPlatform>()
    private var chaoxingAttendanceRequest: Job? = null
    private var chaoxingPendingRequest: Job? = null
    private var chaoxingChatRequest: Job? = null
    private var attendanceSubmissionRequest: Job? = null
    private var courseRequest: Job? = null
    private val platformLoginLock = Mutex()
    private var platformLoginRequest: Job? = null

    fun cancel() {
        cancelled = true
        catalogRequests.values.forEach { it.cancel() }
        catalogRequests.clear()
        invalidatedCatalogCaches.clear()
        chaoxingAttendanceRequest?.cancel()
        chaoxingPendingRequest?.cancel()
        chaoxingChatRequest?.cancel()
        attendanceSubmissionRequest?.cancel()
        courseRequest?.cancel()
        platformLoginRequest?.cancel()
    }

    private fun publish(next: LearningState) {
        if (!active) return
        state = next
        update(next)
    }

    fun loadLearningPage(page: LearningPage, force: Boolean = false) {
        if (page == LearningPage.CHAOXING_ATTENDANCE) {
            loadChaoxingAttendance(force)
            loadChaoxingPendingAttendance(force)
        } else loadCourses(page.platform, force)
    }

    fun loadCourses(platform: LearningPlatform, force: Boolean = false) {
        if (!active || catalogRequests[platform]?.isActive == true ||
            (!force && state.catalog(platform) != LoadState.Idle)
        ) return

        publish(state.withCatalog(platform, LoadState.Loading))
        catalogRequests[platform] = scope.launch {
            var cachedAt: Long? = null
            loadAuthenticated({
                try {
                    val token = session.accessToken
                    if (platform != LearningPlatform.CHAOXING) api.verifyLearningSession(token, platform)
                    val entries = api.courses(token, platform)
                    sessionPersistenceLock.withLock {
                        ensureActive()
                        if (active && courseCache?.save(session, platform, entries) == true) {
                            ensureActive()
                            invalidatedCatalogCaches.remove(platform)
                        }
                    }
                    entries
                } catch (error: StudyApiException) {
                    if (error.problem != ApiProblem.OFFLINE && error.problem != ApiProblem.NETWORK) throw error
                    val cached = sessionPersistenceLock.withLock {
                        if (platform in invalidatedCatalogCaches || !active) throw error
                        courseCache?.load(session, platform) ?: throw error
                    }
                    cachedAt = cached.savedAtMillis
                    cached.entries
                }
            }, platform) { result ->
                state.withCatalog(platform, result, cachedAt)
            }
        }
    }

    private fun loadChaoxingAttendance(force: Boolean) {
        if (!active || chaoxingAttendanceRequest?.isActive == true ||
            (!force && state.chaoxingAttendance != LoadState.Idle)
        ) return

        publish(state.copy(chaoxingAttendance = LoadState.Loading))
        chaoxingAttendanceRequest = scope.launch {
            loadAuthenticated({
                val token = session.accessToken
                api.verifyLearningSession(token, LearningPlatform.CHAOXING)
                api.chaoxingAttendance(token)
            }, LearningPlatform.CHAOXING) { result ->
                state.copy(chaoxingAttendance = result)
            }
        }
    }

    fun loadChaoxingPendingAttendance(force: Boolean = false) {
        if (!active || chaoxingPendingRequest?.isActive == true ||
            (!force && state.chaoxingPendingAttendance != LoadState.Idle)
        ) return
        val pending = state.attendanceSubmission?.takeIf {
            it.unconfirmed && it.page == LearningPage.CHAOXING_ATTENDANCE &&
                (it.target as? AttendanceTarget.Chaoxing)?.chat == null
        }
        if (state.chaoxingPendingAttendance !is LoadState.Ready) {
            publish(state.copy(chaoxingPendingAttendance = LoadState.Loading))
        }
        chaoxingPendingRequest = scope.launch {
            loadAuthenticated(
                request = { api.chaoxingPendingAttendance(session.accessToken) },
                platform = LearningPlatform.CHAOXING,
            ) { result ->
                state.copy(chaoxingPendingAttendance = result)
                    .reconcileAttendance(pending, (result as? LoadState.Ready)?.value)
            }
        }
    }

    fun loadChaoxingChatAttendance() {
        if (!active || chaoxingChatRequest?.isActive == true) return
        val pending = state.attendanceSubmission?.takeIf {
            it.unconfirmed && it.page == LearningPage.CHAOXING_ATTENDANCE &&
                (it.target as? AttendanceTarget.Chaoxing)?.chat != null
        }
        if (state.chaoxingChatAttendance !is LoadState.Ready) {
            publish(state.copy(chaoxingChatAttendance = LoadState.Loading))
        }
        chaoxingChatRequest = scope.launch {
            loadAuthenticated(
                request = { api.chaoxingChatAttendance(session.accessToken) },
                platform = LearningPlatform.CHAOXING,
            ) { result ->
                state.copy(chaoxingChatAttendance = result)
                    .reconcileAttendance(pending, (result as? LoadState.Ready)?.value)
            }
        }
    }

    fun submitAttendance(
        page: LearningPage,
        courseKey: String?,
        target: AttendanceTarget,
        username: String,
        password: String,
        proof: AttendanceProof = AttendanceProof.None,
    ): Boolean {
        if (!active || attendanceSubmissionRequest?.isActive == true || !page.attendance) return false
        val previous = state.attendanceSubmission
        if (previous?.page == page && previous.courseKey == courseKey && previous.blocks(target)) return false
        val course = courseKey?.let { state.course(page.platform, it)?.icveCourse }
        val entries = if (page == LearningPage.CHAOXING_ATTENDANCE) {
            val activities = if ((target as? AttendanceTarget.Chaoxing)?.chat != null) {
                state.chaoxingChatAttendance
            } else state.chaoxingPendingAttendance
            (activities as? LoadState.Ready)?.value
        } else {
            val detail = state.detail?.takeIf { it.page == page && it.courseKey == courseKey }
            ((detail?.content as? LoadState.Ready)?.value as? CourseContent.Attendance)?.entries
        }
        if (entries?.any { it.status == AttendanceStatus.NOT_SIGNED && it.target == target } != true) return false
        val submission = AttendanceSubmission(page, courseKey, target, LoadState.Loading)
        publish(state.copy(attendanceSubmission = submission))
        attendanceSubmissionRequest = scope.launch {
            loadAuthenticated({
                val token = session.accessToken
                when (target) {
                    is AttendanceTarget.Chaoxing -> api.submitChaoxingAttendance(token, target, username, password, proof)
                    is AttendanceTarget.Icve -> api.submitIcveAttendance(
                        token, course ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE), target,
                    )
                }
            }) { result ->
                if (state.attendanceSubmission !== submission) return@loadAuthenticated state
                val display = if (result is LoadState.Failed && submission.copy(result = result).blocks(target)) {
                    result.copy(message = "暂未确认签到结果，请先刷新待签到和签到记录。")
                } else result
                state.copy(attendanceSubmission = submission.copy(result = display))
            }
            if (!active || state.attendanceSubmission == null) return@launch
            if (page == LearningPage.CHAOXING_ATTENDANCE) {
                loadChaoxingAttendance(force = true)
                // Refresh the matching activity list for confirmed and unconfirmed results alike so
                // the user can compare it with the records. Reconcile only clears on a signed entry.
                val settled = state.attendanceSubmission
                if (settled != null && (settled.result is LoadState.Ready || settled.unconfirmed)) {
                    if ((target as? AttendanceTarget.Chaoxing)?.chat != null) loadChaoxingChatAttendance()
                    else loadChaoxingPendingAttendance(force = true)
                }
            }
            if (page == LearningPage.ICVE_ATTENDANCE && courseKey != null) {
                val detail = state.detail
                if (detail?.page == page && detail.courseKey == courseKey) loadCourseDetail(page, courseKey)
            }
        }
        return true
    }

    /** Releases an unconfirmed submission once the user has checked the platform attendance records. */
    fun dismissAttendanceSubmission() {
        if (!active || attendanceSubmissionRequest?.isActive == true) return
        val submission = state.attendanceSubmission ?: return
        if (!submission.unconfirmed) return
        publish(state.copy(attendanceSubmission = null))
    }

    fun resetPlatformLogin() {
        platformLoginRequest?.cancel()
        publish(state.copy(login = null))
    }

    fun signInPlatform(platform: LearningPlatform, username: String, password: String) {
        if (platformLoginRequest?.isActive == true || username.isBlank() || password.isEmpty()) return
        authorizePlatform(platform) { token -> api.signInPlatform(token, platform, username.trim(), password) }
    }

    fun startQrLogin(platform: LearningPlatform) {
        authorizePlatform(platform) { token ->
            val authorized = withTimeoutOrNull(120_000) {
                val qr = api.startQrLogin(token, platform)
                var image = qr.image
                showQrCode(platform, image, scanned = false)

                awaitLearningQrApproval(
                    readStatus = { api.qrLoginStatus(token, platform, qr.id) },
                    onProgress = { update ->
                        image = update.image ?: image
                        showQrCode(platform, image, scanned = update.stage == LearningQrStage.SCANNED)
                    },
                )
            }
            if (authorized == null) throw StudyApiException(ApiProblem.QR_LOGIN_EXPIRED)
        }
    }

    private fun showQrCode(platform: LearningPlatform, image: ByteArray, scanned: Boolean) {
        val progress = LoadState.Ready(PlatformLoginResult.ScanCode(image, scanned))
        publish(state.copy(login = PlatformLogin(platform, progress)))
    }

    private fun authorizePlatform(platform: LearningPlatform, authorize: suspend (String) -> Unit) {
        if (!active) return
        platformLoginRequest?.cancel()
        publish(state.copy(login = PlatformLogin(platform, LoadState.Loading)))
        platformLoginRequest = scope.launch {
            loadAuthenticated(
                request = {
                    platformLoginLock.withLock { authorize(session.accessToken) }
                    invalidatePlatform(platform)
                    PlatformLoginResult.Authorized
                },
            ) { result ->
                state.copy(login = PlatformLogin(platform, result))
            }
        }
    }

    fun loadCourseDetail(page: LearningPage, key: String) {
        if (!active) return
        val course = state.course(page.platform, key) ?: return
        val loading = CourseDetail(page, key, LoadState.Loading)
        if (courseRequest?.isActive == true && state.detail == loading) return
        courseRequest?.cancel()
        val pending = state.attendanceSubmission?.takeIf {
            page.attendance && it.unconfirmed && it.page == page && it.courseKey == key
        }
        val visibleDetail = state.detail?.takeIf {
            page.attendance && it.page == page && it.courseKey == key && it.content is LoadState.Ready
        }
        if (visibleDetail == null) publish(state.copy(detail = loading))
        courseRequest = scope.launch {
            loadAuthenticated(
                request = {
                    val token = session.accessToken
                    if (page.attendance) {
                        val icve = course.icveCourse ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE)
                        CourseContent.Attendance(api.icveAttendance(token, icve))
                    } else {
                        CourseContent.Lessons(api.lessons(token, page.platform, course))
                    }
                },
                platform = page.platform,
            ) { result ->
                val entries = ((result as? LoadState.Ready)?.value as? CourseContent.Attendance)?.entries
                state.copy(detail = loading.copy(content = result)).reconcileAttendance(pending, entries)
            }
        }
    }

    suspend fun invalidatePlatform(platform: LearningPlatform, denied: LoadState.Failed? = null) {
        if (!active) return
        val running = currentCoroutineContext()[Job]
        // Keep the request reporting the denial alive while discarding older reads.
        catalogRequests[platform]?.takeUnless { it === running }?.cancel()
        if (platform == LearningPlatform.CHAOXING) {
            chaoxingAttendanceRequest?.takeUnless { it === running }?.cancel()
            chaoxingPendingRequest?.takeUnless { it === running }?.cancel()
            chaoxingChatRequest?.takeUnless { it === running }?.cancel()
        }
        val detail = state.detail
        if (detail?.page?.platform == platform) courseRequest?.takeUnless { it === running }?.cancel()
        invalidatedCatalogCaches.add(platform)
        val reset = state.copy(
            catalogs = if (denied == null) state.catalogs - platform else state.catalogs + (platform to denied),
            cachedCatalogs = state.cachedCatalogs - platform,
            chaoxingAttendance = if (platform == LearningPlatform.CHAOXING) denied ?: LoadState.Idle
                else state.chaoxingAttendance,
            chaoxingPendingAttendance = if (platform == LearningPlatform.CHAOXING) denied ?: LoadState.Idle
                else state.chaoxingPendingAttendance,
            chaoxingChatAttendance = if (platform == LearningPlatform.CHAOXING) denied ?: LoadState.Idle
                else state.chaoxingChatAttendance,
            attendanceSubmission = state.attendanceSubmission?.takeUnless { it.page.platform == platform },
            detail = if (detail?.page?.platform == platform) denied?.let { detail.copy(content = it) } else detail,
        )
        publish(reset)
        withContext(NonCancellable) {
            sessionPersistenceLock.withLock { if (!cancelled) courseCache?.clear(platform) }
        }
    }

    private suspend fun <T> loadAuthenticated(
        request: suspend () -> T,
        platform: LearningPlatform? = null,
        apply: (LoadState<T>) -> LearningState,
    ) {
        if (!active) return
        val result = try {
            LoadState.Ready(request())
        } catch (exception: StudyApiException) {
            currentCoroutineContext().ensureActive()
            if (!active) return
            if (exception.problem == ApiProblem.SESSION_EXPIRED) {
                onSessionExpired(session)
                return
            }
            val failed = LoadState.Failed(exception.message, exception.problem)
            if (platform != null && exception.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED) {
                invalidatePlatform(platform, failed)
                return
            }
            failed
        }
        currentCoroutineContext().ensureActive()
        publish(apply(result))
    }
}

private fun LearningState.withCatalog(
    platform: LearningPlatform,
    result: LoadState<List<CourseEntry>>,
    cachedAt: Long? = null,
) = copy(
    catalogs = catalogs + (platform to result),
    cachedCatalogs = if (cachedAt == null) cachedCatalogs - platform else cachedCatalogs + (platform to cachedAt),
)
