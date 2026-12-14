package asia.iceleo.study.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import asia.iceleo.study.data.AccountSettingsApi
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceProof
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.CourseTaskOptions
import asia.iceleo.study.data.CourseTaskRepository
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.OfflineCourseCache
import asia.iceleo.study.data.SavedStudySession
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.StudySessionStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@HiltViewModel
internal class StudyViewModel @Inject constructor(
    private val sessionStore: StudySessionStore,
    val api: StudyApi = StudyApi(),
    private val courseCache: OfflineCourseCache? = null,
    private val tasks: CourseTaskRepository = CourseTaskRepository(api, null),
) : ViewModel() {
    private val mutableState = MutableStateFlow<SessionState>(SessionState.Preparing)
    val state = mutableState.asStateFlow()
    private val signedIn get() = state.value as? SessionState.SignedIn
    private val sessionPersistenceLock = Mutex()
    private val accountEmailLock = Mutex()
    private var wallet: WalletStore? = null
    private var learning: LearningStore? = null
    private var announcementsRequest: Job? = null
    private var dashboardRequest: Job? = null
    private var courseStopRequest: Job? = null
    private val courseTaskCreationRequests = mutableMapOf<CourseTaskKey, Job>()
    private val logs = TaskLogLoader(
        viewModelScope, api,
        currentLogs = { signedIn?.taskLogs },
        updateLogs = { session, value ->
            if (isActiveSession(session)) updateSignedIn { it.copy(taskLogs = value) }
        },
        onSessionExpired = ::expireSession,
    )

    init {
        viewModelScope.launch {
            val cached = sessionStore.load()
            if (cached == null) mutableState.value = SessionState.SignedOut()
            else activate(cached.email, cached.session, saved = cached.saved)
        }
    }

    private suspend fun activate(email: String, session: StudySession, saved: Boolean) {
        val (receipts, receiptsError) = restoreReceipts(session)
        wallet = WalletStore(viewModelScope, api, session, ::expireSession) { next ->
            if (isActiveSession(session)) updateSignedIn {
                it.copy(balance = next.balance, wallet = next.wallet, recharge = next.recharge)
            }
        }
        learning = LearningStore(
            viewModelScope, api, session, courseCache, sessionPersistenceLock, ::expireSession,
        ) { next ->
            if (isActiveSession(session)) updateSignedIn { it.copy(learning = next) }
        }
        mutableState.value = SessionState.SignedIn(
            email, session, sessionSaved = saved, courseTaskReceipts = receipts, receiptsError = receiptsError,
        )
        refreshBalance()
    }

    /**
     * Reads the receipts remembered for [session]. A pending marker becomes an unconfirmed result so
     * the user reviews the platform task list; a confirmed id stays openable. A read failure is
     * reported separately so the page can offer a retry instead of silently showing no tasks.
     */
    private suspend fun restoreReceipts(
        session: StudySession,
    ): Pair<Map<CourseTaskKey, LoadState<String>>, String?> = try {
        val restored = tasks.restore(session).mapNotNull { receipt ->
            val key = CourseTaskKey(receipt.page, receipt.course)
            val confirmed = receipt.taskId
            val result = when {
                receipt.pending -> LoadState.Failed(
                    ApiProblem.COURSE_TASK_UNCONFIRMED.message,
                    ApiProblem.COURSE_TASK_UNCONFIRMED,
                )
                confirmed != null -> LoadState.Ready(confirmed)
                else -> null
            }
            result?.let { key to it }
        }.toMap()
        restored to null
    } catch (error: StudyApiException) {
        emptyMap<CourseTaskKey, LoadState<String>>() to error.message
    }

    fun signIn(email: String, password: String) {
        val current = mutableState.value as? SessionState.SignedOut ?: return
        if (current.busy) return
        mutableState.value = SessionState.SignedOut(email = email, busy = true)
        viewModelScope.launch {
            try {
                val session = api.signIn(email, password)
                enterSignedIn(email, session)
            } catch (exception: StudyApiException) {
                mutableState.value = SessionState.SignedOut(email, message = exception.message)
            }
        }
    }

    fun completeRegistration(email: String, session: StudySession) {
        val current = mutableState.value as? SessionState.SignedOut ?: return
        if (current.busy) return
        mutableState.value = current.copy(email = email, busy = true, message = null)
        viewModelScope.launch { enterSignedIn(email, session) }
    }

    fun prepareSignIn(email: String) {
        val current = mutableState.value as? SessionState.SignedOut ?: return
        if (!current.busy) mutableState.value = current.copy(email = email, message = null)
    }

    suspend fun changeAccountEmail(session: StudySession, email: String): String = viewModelScope.async {
        accountEmailLock.withLock {
            val current = mutableState.value as? SessionState.SignedIn
            if (current?.session !== session) throw StudyApiException(ApiProblem.SESSION_EXPIRED)
            val updated = AccountSettingsApi(api, session.accessToken).updateEmail(email)
            sessionPersistenceLock.withLock {
                val active = mutableState.value as? SessionState.SignedIn
                if (active != null && active.session === session && active.email != updated) {
                    val saved = sessionStore.save(SavedStudySession(updated, session))
                    updateSignedIn { state ->
                        if (state.session === session) {
                            state.copy(email = updated, sessionSaved = saved)
                        } else state
                    }
                }
            }
            updated
        }
    }.await()

    private suspend fun enterSignedIn(email: String, session: StudySession) {
        val saved = sessionPersistenceLock.withLock { sessionStore.save(SavedStudySession(email, session)) }
        activate(email, session, saved)
    }

    fun expireSession(session: StudySession) {
        if (isActiveSession(session)) signOut(ApiProblem.SESSION_EXPIRED.message)
    }

    /** Retries persisting the active session, used when a restored session could not be saved. */
    fun retrySessionSave() {
        val current = signedIn ?: return
        viewModelScope.launch {
            val saved = sessionPersistenceLock.withLock {
                sessionStore.save(SavedStudySession(current.email, current.session))
            }
            updateSignedIn { state ->
                if (state.session === current.session) state.copy(sessionSaved = saved) else state
            }
        }
    }

    /** Re-reads task receipts after a storage failure so the task list is not silently empty. */
    fun retryCourseTaskReceipts() {
        val current = signedIn ?: return
        viewModelScope.launch {
            val (restored, error) = restoreReceipts(current.session)
            updateSignedIn { state ->
                if (state.session !== current.session) state
                else state.copy(courseTaskReceipts = state.courseTaskReceipts + restored, receiptsError = error)
            }
        }
    }

    suspend fun vaultItems(session: StudySession) = AccountSettingsApi(api, session.accessToken).vaultItems()

    fun refreshBalance(force: Boolean = false) { wallet?.refreshBalance(force) }
    fun refreshWallet() { wallet?.refreshWallet() }
    fun refreshWalletLedger() { wallet?.refreshWalletLedger() }
    fun refreshWalletOrders() { wallet?.refreshWalletOrders() }
    fun loadRechargeTiers() { wallet?.loadRechargeTiers() }
    fun redeemPoints(code: String) { wallet?.redeemPoints(code) }
    fun clearRedemptionResult() { wallet?.clearRedemptionResult() }
    suspend fun lookupOrder(number: String) = wallet?.lookupOrder(number)

    fun loadLearningPage(page: LearningPage, force: Boolean = false) {
        learning?.loadLearningPage(page, force)
    }

    fun loadCourses(platform: LearningPlatform, force: Boolean = false) {
        learning?.loadCourses(platform, force)
    }

    fun loadCourseDetail(page: LearningPage, key: String) { learning?.loadCourseDetail(page, key) }
    fun loadChaoxingPendingAttendance(force: Boolean = false) { learning?.loadChaoxingPendingAttendance(force) }
    fun loadChaoxingChatAttendance() { learning?.loadChaoxingChatAttendance() }
    fun resetPlatformLogin() { learning?.resetPlatformLogin() }
    fun startQrLogin(platform: LearningPlatform) { learning?.startQrLogin(platform) }
    fun signInPlatform(platform: LearningPlatform, username: String, password: String) {
        learning?.signInPlatform(platform, username, password)
    }

    fun submitAttendance(
        page: LearningPage,
        courseKey: String?,
        target: AttendanceTarget,
        username: String,
        password: String,
        proof: AttendanceProof = AttendanceProof.None,
    ): Boolean = learning?.submitAttendance(page, courseKey, target, username, password, proof) == true

    /** Releases an unconfirmed attendance submission after the user checked the platform records. */
    fun dismissAttendanceSubmission() {
        learning?.dismissAttendanceSubmission()
    }

    fun loadDashboardTasks() {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (dashboardRequest?.isActive == true) return

        updateSignedIn {
            it.copy(dashboardTasks = DashboardTaskSource.entries.associateWith { LoadState.Loading })
        }
        dashboardRequest = viewModelScope.launch {
            DashboardTaskSource.entries.forEach { source ->
                launch {
                    loadAuthenticated({ api.dashboardTasks(current.session.accessToken, source) }) { state, tasks ->
                        state.copy(dashboardTasks = state.dashboardTasks + (source to tasks))
                    }
                }
            }
        }
    }

    fun loadTaskLogs(source: DashboardTaskSource, taskId: String, more: Boolean = false, afterCurrent: Boolean = false) {
        val session = signedIn?.session ?: return
        logs.load(session, source, taskId, more, afterCurrent)
    }

    fun startCourseTask(key: CourseTaskKey, options: CourseTaskOptions) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (key.page.attendance || courseTaskCreationRequests[key]?.isActive == true ||
            key.page.platform in current.learning.cachedCatalogs
        ) return
        val course = current.learning.course(key.page.platform, key.courseKey) ?: return
        val courseId = if (key.page.platform == LearningPlatform.ICVE) course.icveCourse?.courseId else key.courseKey
        if (courseId.isNullOrBlank()) return
        val detail = current.learning.detail
        if (detail?.page != key.page || detail.courseKey != key.courseKey || detail.content !is LoadState.Ready) return
        val previous = current.courseTaskReceipts[key] as? LoadState.Failed
        if (previous?.problem == ApiProblem.COURSE_TASK_UNCONFIRMED) return

        updateSignedIn { it.copy(courseTaskReceipts = it.courseTaskReceipts + (key to LoadState.Loading)) }
        courseTaskCreationRequests[key] = viewModelScope.launch {
            loadAuthenticated({
                tasks.start(current.session, key.page, key.courseKey, courseId, options)
            }) { state, result ->
                state.copy(courseTaskReceipts = state.courseTaskReceipts + (key to result))
            }
            if (!isActiveSession(current.session)) return@launch
            val failure = signedIn?.courseTaskReceipts?.get(key) as? LoadState.Failed
            if (failure?.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED) {
                updateSignedIn { it.copy(courseTaskReceipts = it.courseTaskReceipts - key) }
                learning?.invalidatePlatform(key.page.platform, failure)
            }
        }
    }

    fun dismissCourseTaskFailure(key: CourseTaskKey, problem: ApiProblem) {
        val current = signedIn ?: return
        val failure = current.courseTaskReceipts[key] as? LoadState.Failed ?: return
        if (failure.problem != problem || courseTaskCreationRequests[key]?.isActive == true) return
        courseTaskCreationRequests[key] = viewModelScope.launch {
            if (problem == ApiProblem.COURSE_TASK_UNCONFIRMED) {
                try {
                    tasks.dismiss(current.session, key.page, key.courseKey)
                } catch (error: StudyApiException) {
                    if (isActiveSession(current.session)) updateSignedIn {
                        val failed = failure.copy(message = error.message)
                        it.copy(courseTaskReceipts = it.courseTaskReceipts + (key to failed))
                    }
                    return@launch
                }
            }
            if (isActiveSession(current.session)) updateSignedIn {
                it.copy(courseTaskReceipts = it.courseTaskReceipts - key)
            }
        }
    }

    fun stopChaoxingTask(taskId: String) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        val previous = current.courseTaskStop
        if (courseStopRequest?.isActive == true ||
            (previous?.taskId == taskId && previous.result is LoadState.Ready)
        ) return
        updateSignedIn { it.copy(courseTaskStop = CourseTaskStop(taskId, LoadState.Loading)) }
        courseStopRequest = viewModelScope.launch {
            loadAuthenticated({ api.stopChaoxingTask(current.session.accessToken, taskId) }) { state, result ->
                val display = if (result is LoadState.Failed &&
                    result.problem in setOf(ApiProblem.NETWORK, ApiProblem.SERVER, ApiProblem.INVALID_RESPONSE)
                ) result.copy(message = "暂未确认结束请求是否送达，请查看任务状态。") else result
                state.copy(courseTaskStop = CourseTaskStop(taskId, display))
            }
        }
    }

    fun loadAnnouncements(force: Boolean = false) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (announcementsRequest?.isActive == true ||
            (!force && current.announcements != LoadState.Idle)
        ) return

        updateSignedIn { it.copy(announcements = LoadState.Loading) }
        announcementsRequest = viewModelScope.launch {
            try {
                val announcements = api.announcements()
                updateSignedIn { it.copy(announcements = LoadState.Ready(announcements)) }
            } catch (exception: StudyApiException) {
                updateSignedIn {
                    it.copy(announcements = LoadState.Failed(exception.problem.message))
                }
            }
        }
    }

    fun signOut(message: String? = null) {
        val current = signedIn ?: return
        mutableState.value = SessionState.Preparing
        wallet?.cancel()
        wallet = null
        learning?.cancel()
        learning = null
        announcementsRequest?.cancel()
        dashboardRequest?.cancel()
        logs.cancel()
        courseStopRequest?.cancel()
        val requests = courseTaskCreationRequests.values.toList()
        requests.forEach { it.cancel() }
        courseTaskCreationRequests.clear()
        viewModelScope.launch {
            requests.forEach { it.join() }
            val cleared = sessionPersistenceLock.withLock {
                val sessionCleared = sessionStore.clear()
                val coursesCleared = courseCache?.clear() != false
                val receiptsCleared = tasks.clear(current.session)
                sessionCleared && coursesCleared && receiptsCleared
            }
            mutableState.value = SessionState.SignedOut(
                email = current.email,
                message = if (cleared) message else "无法清除设备上的登录缓存。",
            )
        }
    }

    private fun isActiveSession(session: StudySession): Boolean = signedIn?.session === session

    private suspend fun <T> loadAuthenticated(
        request: suspend () -> T,
        apply: (SessionState.SignedIn, LoadState<T>) -> SessionState.SignedIn,
    ) {
        val session = signedIn?.session ?: return
        val result = try {
            LoadState.Ready(request())
        } catch (exception: StudyApiException) {
            currentCoroutineContext().ensureActive()
            if (exception.problem == ApiProblem.SESSION_EXPIRED) {
                expireSession(session)
                return
            }
            LoadState.Failed(exception.message, exception.problem)
        }
        currentCoroutineContext().ensureActive()
        if (isActiveSession(session)) updateSignedIn { apply(it, result) }
    }

    private fun updateSignedIn(update: (SessionState.SignedIn) -> SessionState.SignedIn) {
        mutableState.update { current ->
            if (current is SessionState.SignedIn) update(current) else current
        }
    }
}
