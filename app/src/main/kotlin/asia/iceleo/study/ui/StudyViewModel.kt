package asia.iceleo.study.ui

import android.net.ConnectivityManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewModelScope
import asia.iceleo.study.data.AccountSettingsApi
import asia.iceleo.study.data.Announcement
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceProof
import asia.iceleo.study.data.AttendanceResult
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.CourseTaskOptions
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskLog
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.EncryptedOfflineCourseCache
import asia.iceleo.study.data.EncryptedStudySessionStore
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.LearningQrStage
import asia.iceleo.study.data.MAX_VISIBLE_TASK_LOGS
import asia.iceleo.study.data.OfflineCourseCache
import asia.iceleo.study.data.PointsEntry
import asia.iceleo.study.data.RechargeOrder
import asia.iceleo.study.data.RechargeTier
import asia.iceleo.study.data.SavedStudySession
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.StudySessionStore
import asia.iceleo.study.data.awaitLearningQrApproval
import java.math.BigDecimal
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface LoadState<out T> {
    data object Idle : LoadState<Nothing>
    data object Loading : LoadState<Nothing>
    data class Ready<T>(val value: T) : LoadState<T>
    data class Failed(val message: String, val problem: ApiProblem? = null) : LoadState<Nothing>
}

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
        val recharge: RechargeState = RechargeState(),
        val taskLogs: TaskLogs? = null,
        val courseTaskStop: CourseTaskStop? = null,
        val courseTaskReceipts: Map<CourseTaskKey, LoadState<String>> = emptyMap(),
    ) : SessionState
}

internal data class CourseTaskStop(val taskId: String, val result: LoadState<Unit>)
internal data class CourseTaskKey(val page: LearningPage, val courseKey: String)

internal data class WalletHistory(
    val ledger: LoadState<List<PointsEntry>> = LoadState.Idle,
    val orders: LoadState<List<RechargeOrder>> = LoadState.Idle,
)

internal data class RechargeState(
    val tiers: LoadState<List<RechargeTier>> = LoadState.Idle,
    val redemption: LoadState<BigDecimal> = LoadState.Idle,
) {
    fun acceptsCode(code: String): Boolean = redemption == LoadState.Idle && code.isNotBlank()
}

internal data class TaskLogs(
    val source: DashboardTaskSource,
    val taskId: String,
    val entries: List<DashboardTaskLog> = emptyList(),
    val cursor: Long = 0,
    val loading: Boolean = false,
    val message: String? = null,
) {
    fun matches(source: DashboardTaskSource, taskId: String): Boolean =
        this.source == source && this.taskId == taskId
}

internal data class LearningState(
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

internal data class AttendanceSubmission(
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

private fun LearningState.reconcileAttendance(
    pending: AttendanceSubmission?,
    entries: List<AttendanceEntry>?,
): LearningState = if (pending != null && pending == attendanceSubmission && entries?.any {
        it.target == pending.target && it.status == AttendanceStatus.NOT_SIGNED
    } == true
) copy(attendanceSubmission = null) else this

internal sealed interface PlatformLoginResult {
    data object Authorized : PlatformLoginResult
    data class ScanCode(val image: ByteArray, val scanned: Boolean) : PlatformLoginResult
}

internal data class PlatformLogin(val platform: LearningPlatform, val state: LoadState<PlatformLoginResult>)

internal data class CourseDetail(
    val page: LearningPage,
    val courseKey: String,
    val content: LoadState<CourseContent>,
)

internal class StudyViewModel(
    private val sessionStore: StudySessionStore,
    val api: StudyApi = StudyApi(),
    private val courseCache: OfflineCourseCache? = null,
) : ViewModel() {
    private val mutableState = MutableStateFlow<SessionState>(SessionState.Preparing)
    val state = mutableState.asStateFlow()

    private var balanceRequest: Job? = null
    private var announcementsRequest: Job? = null
    private var walletLedgerRequest: Job? = null
    private var walletOrdersRequest: Job? = null
    private var dashboardRequest: Job? = null
    private var taskLogRequest: Job? = null
    private var finalTaskLogRead: Pair<DashboardTaskSource, String>? = null
    private var courseStopRequest: Job? = null
    private val courseTaskCreationRequests = mutableMapOf<CourseTaskKey, Job>()
    private var tiersRequest: Job? = null
    private var redemptionRequest: Job? = null
    private val catalogRequests = mutableMapOf<LearningPlatform, Job>()
    private val invalidatedCatalogCaches = mutableSetOf<LearningPlatform>()
    private var chaoxingAttendanceRequest: Job? = null
    private var chaoxingPendingRequest: Job? = null
    private var chaoxingChatRequest: Job? = null
    private var attendanceSubmissionRequest: Job? = null
    private var courseRequest: Job? = null
    private val platformLoginLock = Mutex()
    private val sessionPersistenceLock = Mutex()
    private val accountEmailLock = Mutex()
    private var platformLoginRequest: Job? = null

    init {
        viewModelScope.launch {
            val cached = sessionStore.load()
            if (cached == null) {
                mutableState.value = SessionState.SignedOut()
            } else {
                mutableState.value = SessionState.SignedIn(cached.email, cached.session)
                refreshBalance()
            }
        }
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
        mutableState.value = SessionState.SignedIn(email, session, sessionSaved = saved)
        refreshBalance()
    }

    fun refreshBalance(force: Boolean = false) {
        val session = (mutableState.value as? SessionState.SignedIn)?.session ?: return
        if (!force && balanceRequest?.isActive == true) return
        balanceRequest?.cancel()
        updateSignedIn { it.copy(balance = LoadState.Loading) }
        balanceRequest = viewModelScope.launch {
            loadAuthenticated({ api.balance(session.accessToken) }) { state, balance ->
                state.copy(balance = balance)
            }
        }
    }

    fun refreshWallet() {
        refreshWalletLedger(force = true)
        refreshWalletOrders(force = true)
    }

    fun refreshWalletLedger(force: Boolean = false) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (!force && walletLedgerRequest?.isActive == true) return
        walletLedgerRequest?.cancel()
        updateSignedIn { it.copy(wallet = it.wallet.copy(ledger = LoadState.Loading)) }
        walletLedgerRequest = viewModelScope.launch {
            loadAuthenticated({ api.pointsLedger(current.session.accessToken) }) { state, ledger ->
                state.copy(wallet = state.wallet.copy(ledger = ledger))
            }
        }
    }

    fun refreshWalletOrders(force: Boolean = false) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (!force && walletOrdersRequest?.isActive == true) return
        walletOrdersRequest?.cancel()
        updateSignedIn { it.copy(wallet = it.wallet.copy(orders = LoadState.Loading)) }
        walletOrdersRequest = viewModelScope.launch {
            loadAuthenticated({ api.rechargeOrders(current.session.accessToken) }) { state, orders ->
                state.copy(wallet = state.wallet.copy(orders = orders))
            }
        }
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
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (source.logPath == null) return
        val previous = current.taskLogs?.takeIf { it.matches(source, taskId) }
        if (previous?.loading == true) {
            if (afterCurrent) finalTaskLogRead = source to taskId
            return
        }
        if (previous != null && !more) return
        finalTaskLogRead = null
        taskLogRequest?.cancel()
        val loading = (previous ?: TaskLogs(source, taskId)).copy(loading = true, message = null)
        updateSignedIn { it.copy(taskLogs = loading) }
        taskLogRequest = viewModelScope.launch {
            loadAuthenticated({
                api.dashboardTaskLogs(current.session.accessToken, source, taskId, loading.cursor)
            }) { state, result ->
                if (state.taskLogs != loading) return@loadAuthenticated state
                val logs = when (result) {
                    is LoadState.Ready -> loading.copy(
                        entries = (loading.entries + result.value.entries).takeLast(MAX_VISIBLE_TASK_LOGS),
                        cursor = result.value.cursor,
                        loading = false,
                    )
                    is LoadState.Failed -> loading.copy(loading = false, message = result.message)
                    else -> loading
                }
                state.copy(taskLogs = logs)
            }
            if (isActiveSession(current.session) && finalTaskLogRead == (source to taskId)) {
                finalTaskLogRead = null
                loadTaskLogs(source, taskId, more = true)
            }
        }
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
                val token = current.session.accessToken
                when (key.page.platform) {
                    LearningPlatform.CHAOXING -> api.startChaoxingTask(token, courseId, options)
                    LearningPlatform.ZHIHUISHU -> api.startZhihuishuTask(token, courseId, options)
                    LearningPlatform.ICVE -> api.startIcveTask(token, courseId, options.emailNotify)
                }
            }, key.page.platform) { state, result ->
                val receipt = if (result is LoadState.Failed && result.problem == ApiProblem.INVALID_RESPONSE) {
                    val problem = ApiProblem.COURSE_TASK_UNCONFIRMED
                    LoadState.Failed(problem.message, problem)
                } else result
                state.copy(courseTaskReceipts = state.courseTaskReceipts + (key to receipt))
            }
        }
    }

    fun dismissCourseTaskFailure(key: CourseTaskKey, problem: ApiProblem) {
        updateSignedIn { state ->
            val receipt = state.courseTaskReceipts[key] as? LoadState.Failed
            if (receipt?.problem == problem) state.copy(courseTaskReceipts = state.courseTaskReceipts - key)
            else state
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

    fun loadRechargeTiers() {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (tiersRequest?.isActive == true) return

        updateSignedIn { it.copy(recharge = it.recharge.copy(tiers = LoadState.Loading)) }
        tiersRequest = viewModelScope.launch {
            loadAuthenticated({ api.rechargeTiers(current.session.accessToken) }) { state, result ->
                state.copy(recharge = state.recharge.copy(tiers = result))
            }
        }
    }

    fun redeemPoints(code: String) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (redemptionRequest?.isActive == true || !current.recharge.acceptsCode(code)) return

        updateSignedIn { it.copy(recharge = it.recharge.copy(redemption = LoadState.Loading)) }
        redemptionRequest = viewModelScope.launch {
            loadAuthenticated({ api.redeemPoints(current.session.accessToken, code.trim()) }) { state, result ->
                state.copy(recharge = state.recharge.copy(redemption = result))
            }
            val active = mutableState.value as? SessionState.SignedIn ?: return@launch
            val result = active.recharge.redemption
            if (active.session === current.session && (result is LoadState.Ready ||
                    (result is LoadState.Failed && result.problem == ApiProblem.REDEMPTION_UNCONFIRMED))) {
                // A dropped response can arrive after the server applies the code.
                refreshBalance(force = true)
                refreshWalletLedger(force = true)
            }
        }
    }

    fun clearRedemptionResult() {
        if (redemptionRequest?.isActive == true) return
        updateSignedIn { it.copy(recharge = it.recharge.copy(redemption = LoadState.Idle)) }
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

    fun loadLearningPage(page: LearningPage, force: Boolean = false) {
        if (page == LearningPage.CHAOXING_ATTENDANCE) {
            loadChaoxingAttendance(force)
            loadChaoxingPendingAttendance(force)
        } else loadCourses(page.platform, force)
    }

    fun loadCourses(platform: LearningPlatform, force: Boolean = false) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (catalogRequests[platform]?.isActive == true ||
            (!force && current.learning.catalog(platform) != LoadState.Idle)
        ) return

        updateSignedIn { it.withCatalog(platform, LoadState.Loading) }
        catalogRequests[platform] = viewModelScope.launch {
            var cachedAt: Long? = null
            loadAuthenticated({
                try {
                    val token = current.session.accessToken
                    if (platform != LearningPlatform.CHAOXING) api.verifyLearningSession(token, platform)
                    val entries = api.courses(token, platform)
                    sessionPersistenceLock.withLock {
                        if ((mutableState.value as? SessionState.SignedIn)?.session === current.session) {
                            if (courseCache?.save(current.session, platform, entries) == true) {
                                invalidatedCatalogCaches.remove(platform)
                            }
                        }
                    }
                    entries
                } catch (error: StudyApiException) {
                    if (error.problem != ApiProblem.OFFLINE && error.problem != ApiProblem.NETWORK) throw error
                    val cached = sessionPersistenceLock.withLock {
                        if (platform in invalidatedCatalogCaches || !isActiveSession(current.session)) throw error
                        courseCache?.load(current.session, platform) ?: throw error
                    }
                    cachedAt = cached.savedAtMillis
                    cached.entries
                }
            }, platform) { state, result ->
                state.withCatalog(platform, result, cachedAt)
            }
        }
    }

    private fun loadChaoxingAttendance(force: Boolean) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (chaoxingAttendanceRequest?.isActive == true ||
            (!force && current.learning.chaoxingAttendance != LoadState.Idle)
        ) return

        updateSignedIn { it.copy(learning = it.learning.copy(chaoxingAttendance = LoadState.Loading)) }
        chaoxingAttendanceRequest = viewModelScope.launch {
            loadAuthenticated({
                val token = current.session.accessToken
                api.verifyLearningSession(token, LearningPlatform.CHAOXING)
                api.chaoxingAttendance(token)
            }, LearningPlatform.CHAOXING) { state, result ->
                state.copy(learning = state.learning.copy(chaoxingAttendance = result))
            }
        }
    }

    fun loadChaoxingPendingAttendance(force: Boolean = false) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (chaoxingPendingRequest?.isActive == true ||
            (!force && current.learning.chaoxingPendingAttendance != LoadState.Idle)
        ) return
        val pending = current.learning.attendanceSubmission?.takeIf { it.unconfirmed &&
            it.page == LearningPage.CHAOXING_ATTENDANCE && (it.target as? AttendanceTarget.Chaoxing)?.chat == null }
        if (current.learning.chaoxingPendingAttendance !is LoadState.Ready) {
            updateSignedIn { it.copy(learning = it.learning.copy(chaoxingPendingAttendance = LoadState.Loading)) }
        }
        chaoxingPendingRequest = viewModelScope.launch {
            loadAuthenticated({ api.chaoxingPendingAttendance(current.session.accessToken) }, LearningPlatform.CHAOXING) { state, result ->
                state.copy(learning = state.learning.copy(chaoxingPendingAttendance = result)
                    .reconcileAttendance(pending, (result as? LoadState.Ready)?.value))
            }
        }
    }

    fun loadChaoxingChatAttendance() {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (chaoxingChatRequest?.isActive == true) return
        val pending = current.learning.attendanceSubmission?.takeIf { it.unconfirmed &&
            it.page == LearningPage.CHAOXING_ATTENDANCE && (it.target as? AttendanceTarget.Chaoxing)?.chat != null }
        if (current.learning.chaoxingChatAttendance !is LoadState.Ready) {
            updateSignedIn { it.copy(learning = it.learning.copy(chaoxingChatAttendance = LoadState.Loading)) }
        }
        chaoxingChatRequest = viewModelScope.launch {
            loadAuthenticated({ api.chaoxingChatAttendance(current.session.accessToken) }, LearningPlatform.CHAOXING) { state, result ->
                state.copy(learning = state.learning.copy(chaoxingChatAttendance = result)
                    .reconcileAttendance(pending, (result as? LoadState.Ready)?.value))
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
        val current = mutableState.value as? SessionState.SignedIn ?: return false
        if (attendanceSubmissionRequest?.isActive == true || !page.attendance) return false
        val previous = current.learning.attendanceSubmission
        if (previous?.page == page && previous.courseKey == courseKey && previous.blocks(target)) return false
        val course = courseKey?.let { current.learning.course(page.platform, it)?.icveCourse }
        val entries = if (page == LearningPage.CHAOXING_ATTENDANCE) {
            val activities = if ((target as? AttendanceTarget.Chaoxing)?.chat != null) {
                current.learning.chaoxingChatAttendance
            } else current.learning.chaoxingPendingAttendance
            (activities as? LoadState.Ready)?.value
        } else {
            val detail = current.learning.detail?.takeIf { it.page == page && it.courseKey == courseKey }
            ((detail?.content as? LoadState.Ready)?.value as? CourseContent.Attendance)?.entries
        }
        if (entries?.any { it.status == AttendanceStatus.NOT_SIGNED && it.target == target } != true) return false
        val submission = AttendanceSubmission(page, courseKey, target, LoadState.Loading)
        updateSignedIn { it.copy(learning = it.learning.copy(attendanceSubmission = submission)) }
        attendanceSubmissionRequest = viewModelScope.launch {
            loadAuthenticated({
                val token = current.session.accessToken
                when (target) {
                    is AttendanceTarget.Chaoxing -> api.submitChaoxingAttendance(token, target, username, password, proof)
                    is AttendanceTarget.Icve -> api.submitIcveAttendance(
                        token, course ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE), target,
                    )
                }
            }) { state, result ->
                val display = if (result is LoadState.Failed && submission.copy(result = result).blocks(target)) {
                    result.copy(message = "暂未确认签到结果，请先刷新待签到和签到记录。")
                } else result
                state.copy(learning = state.learning.copy(attendanceSubmission = submission.copy(result = display)))
            }
            if (!isActiveSession(current.session)) return@launch
            if (page == LearningPage.CHAOXING_ATTENDANCE) {
                loadChaoxingAttendance(force = true)
                if ((mutableState.value as? SessionState.SignedIn)?.learning?.attendanceSubmission?.result is LoadState.Ready) {
                    if ((target as? AttendanceTarget.Chaoxing)?.chat != null) loadChaoxingChatAttendance()
                    else loadChaoxingPendingAttendance(force = true)
                }
            }
            if (page == LearningPage.ICVE_ATTENDANCE && courseKey != null) {
                val active = (mutableState.value as? SessionState.SignedIn)?.learning?.detail
                if (active?.page == page && active.courseKey == courseKey) loadCourseDetail(page, courseKey)
            }
        }
        return true
    }

    fun resetPlatformLogin() {
        platformLoginRequest?.cancel()
        updateSignedIn { it.copy(learning = it.learning.copy(login = null)) }
    }

    fun signInPlatform(platform: LearningPlatform, username: String, password: String) {
        if (platformLoginRequest?.isActive == true || username.isBlank() || password.isEmpty()) return
        authorizePlatform(platform) { token -> api.signInPlatform(token, platform, username.trim(), password) }
    }

    fun startQrLogin(platform: LearningPlatform) {
        authorizePlatform(platform) { token ->
            val authorized = withTimeoutOrNull(120_000) {
                val session = api.startQrLogin(token, platform)
                var image = session.image
                showQrCode(platform, image, scanned = false)

                awaitLearningQrApproval(
                    readStatus = { api.qrLoginStatus(token, platform, session.id) },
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
        updateSignedIn { it.copy(learning = it.learning.copy(login = PlatformLogin(platform, progress))) }
    }

    private fun authorizePlatform(platform: LearningPlatform, authorize: suspend (String) -> Unit) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        platformLoginRequest?.cancel()
        updateSignedIn { it.copy(learning = it.learning.copy(login = PlatformLogin(platform, LoadState.Loading))) }
        platformLoginRequest = viewModelScope.launch {
            loadAuthenticated(
                request = {
                    // A canceled request can still be finishing on the server.
                    platformLoginLock.withLock { authorize(current.session.accessToken) }
                    invalidatePlatform(current.session, platform)
                    PlatformLoginResult.Authorized
                },
            ) { state, result ->
                state.copy(learning = state.learning.copy(login = PlatformLogin(platform, result)))
            }
        }
    }

    fun loadCourseDetail(page: LearningPage, key: String) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        val course = current.learning.course(page.platform, key) ?: return
        val loading = CourseDetail(page, key, LoadState.Loading)
        if (courseRequest?.isActive == true && current.learning.detail == loading) return
        courseRequest?.cancel()
        val pending = current.learning.attendanceSubmission?.takeIf {
            page.attendance && it.unconfirmed && it.page == page && it.courseKey == key
        }
        val visibleDetail = current.learning.detail?.takeIf {
            page.attendance && it.page == page && it.courseKey == key && it.content is LoadState.Ready
        }
        if (visibleDetail == null) updateSignedIn { it.copy(learning = it.learning.copy(detail = loading)) }
        courseRequest = viewModelScope.launch {
            loadAuthenticated(
                request = {
                    val token = current.session.accessToken
                    if (page.attendance) {
                        val icve = course.icveCourse ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE)
                        CourseContent.Attendance(api.icveAttendance(token, icve))
                    } else {
                        CourseContent.Lessons(api.lessons(token, page.platform, course))
                    }
                },
                platform = page.platform,
            ) { state, result ->
                val entries = ((result as? LoadState.Ready)?.value as? CourseContent.Attendance)?.entries
                state.copy(learning = state.learning.copy(detail = loading.copy(content = result))
                    .reconcileAttendance(pending, entries))
            }
        }
    }

    fun signOut(message: String? = null) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        balanceRequest?.cancel()
        announcementsRequest?.cancel()
        walletLedgerRequest?.cancel()
        walletOrdersRequest?.cancel()
        dashboardRequest?.cancel()
        taskLogRequest?.cancel()
        finalTaskLogRead = null
        courseStopRequest?.cancel()
        courseTaskCreationRequests.values.forEach { it.cancel() }
        courseTaskCreationRequests.clear()
        tiersRequest?.cancel()
        redemptionRequest?.cancel()
        catalogRequests.values.forEach { it.cancel() }
        catalogRequests.clear()
        invalidatedCatalogCaches.clear()
        chaoxingAttendanceRequest?.cancel()
        chaoxingPendingRequest?.cancel()
        chaoxingChatRequest?.cancel()
        attendanceSubmissionRequest?.cancel()
        courseRequest?.cancel()
        platformLoginRequest?.cancel()
        mutableState.value = SessionState.Preparing
        viewModelScope.launch {
            val cleared = sessionPersistenceLock.withLock {
                val sessionCleared = sessionStore.clear()
                val coursesCleared = courseCache?.clear() != false
                sessionCleared && coursesCleared
            }
            mutableState.value = SessionState.SignedOut(
                email = current.email,
                message = if (cleared) message else "无法清除设备上的登录缓存。",
            )
        }
    }

    private fun isActiveSession(session: StudySession): Boolean =
        (mutableState.value as? SessionState.SignedIn)?.session === session

    private suspend fun invalidatePlatform(
        session: StudySession,
        platform: LearningPlatform,
        denied: LoadState.Failed? = null,
    ) {
        val active = mutableState.value as? SessionState.SignedIn ?: return
        if (active.session !== session) return
        val running = currentCoroutineContext()[Job]
        // Keep the request reporting the denial alive while discarding older reads.
        catalogRequests[platform]?.takeUnless { it === running }?.cancel()
        if (platform == LearningPlatform.CHAOXING) {
            chaoxingAttendanceRequest?.takeUnless { it === running }?.cancel()
            chaoxingPendingRequest?.takeUnless { it === running }?.cancel()
            chaoxingChatRequest?.takeUnless { it === running }?.cancel()
        }
        val detail = active.learning.detail
        if (detail?.page?.platform == platform) courseRequest?.takeUnless { it === running }?.cancel()
        // A denied start has no receipt. Keep other courses' in-flight and confirmed requests.
        val deniedStart = courseTaskCreationRequests.entries.firstOrNull { it.value === running }?.key
        invalidatedCatalogCaches.add(platform)
        updateSignedIn { state ->
            val learning = state.learning
            val reset = learning.copy(
                catalogs = if (denied == null) learning.catalogs - platform else learning.catalogs + (platform to denied),
                cachedCatalogs = learning.cachedCatalogs - platform,
                chaoxingAttendance = if (platform == LearningPlatform.CHAOXING) denied ?: LoadState.Idle
                    else learning.chaoxingAttendance,
                chaoxingPendingAttendance = if (platform == LearningPlatform.CHAOXING) denied ?: LoadState.Idle
                    else learning.chaoxingPendingAttendance,
                chaoxingChatAttendance = if (platform == LearningPlatform.CHAOXING) denied ?: LoadState.Idle
                    else learning.chaoxingChatAttendance,
                attendanceSubmission = learning.attendanceSubmission?.takeUnless { it.page.platform == platform },
                detail = if (detail?.page?.platform == platform) denied?.let { detail.copy(content = it) } else detail,
            )
            state.copy(
                learning = reset,
                courseTaskReceipts = if (deniedStart == null) state.courseTaskReceipts else state.courseTaskReceipts - deniedStart,
            )
        }
        withContext(NonCancellable) {
            sessionPersistenceLock.withLock { if (isActiveSession(session)) courseCache?.clear(platform) }
        }
    }

    private suspend fun <T> loadAuthenticated(
        request: suspend () -> T,
        platform: LearningPlatform? = null,
        apply: (SessionState.SignedIn, LoadState<T>) -> SessionState.SignedIn,
    ) {
        val session = (mutableState.value as? SessionState.SignedIn)?.session ?: return
        val result = try {
            LoadState.Ready(request())
        } catch (exception: StudyApiException) {
            currentCoroutineContext().ensureActive()
            if (!isActiveSession(session)) return
            if (exception.problem == ApiProblem.SESSION_EXPIRED) {
                signOut(exception.message)
                return
            }
            val failed = LoadState.Failed(exception.message, exception.problem)
            if (platform != null && exception.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED) {
                invalidatePlatform(session, platform, failed)
                return
            }
            failed
        }
        currentCoroutineContext().ensureActive()
        updateSignedIn { if (it.session === session) apply(it, result) else it }
    }

    private fun updateSignedIn(update: (SessionState.SignedIn) -> SessionState.SignedIn) {
        mutableState.update { current ->
            if (current is SessionState.SignedIn) update(current) else current
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val application = checkNotNull(this[APPLICATION_KEY])
                val network = application.getSystemService(ConnectivityManager::class.java)
                StudyViewModel(
                    sessionStore = EncryptedStudySessionStore(application),
                    api = StudyApi(networkAvailable = network?.let { manager -> { manager.activeNetwork != null } }),
                    courseCache = EncryptedOfflineCourseCache(application),
                )
            }
        }
    }
}

private fun SessionState.SignedIn.withCatalog(
    platform: LearningPlatform,
    state: LoadState<List<CourseEntry>>,
    cachedAt: Long? = null,
) = copy(learning = learning.copy(
    catalogs = learning.catalogs + (platform to state),
    cachedCatalogs = if (cachedAt == null) learning.cachedCatalogs - platform
        else learning.cachedCatalogs + (platform to cachedAt),
))
