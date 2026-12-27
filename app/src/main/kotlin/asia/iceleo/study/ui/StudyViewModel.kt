package asia.iceleo.study.ui

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import asia.iceleo.study.data.AccountServicesApi
import asia.iceleo.study.data.AccountSettingsApi
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceProof
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseTaskOptions
import asia.iceleo.study.data.CourseTaskRepository
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import asia.iceleo.study.data.LearningAccount
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.OfflineCourseCache
import asia.iceleo.study.data.PaymentMethod
import asia.iceleo.study.data.RechargeTier
import asia.iceleo.study.data.SavedStudySession
import asia.iceleo.study.data.SignSharePhoto
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.StudySessionStore
import asia.iceleo.study.notify.NotificationCenter
import asia.iceleo.study.notify.DeadlineCenter
import asia.iceleo.study.notify.DeadlineBook
import asia.iceleo.study.data.allLessonsFinished
import asia.iceleo.study.notify.TaskCompletion
import asia.iceleo.study.widget.WidgetSync
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
    private val notificationCenter: NotificationCenter? = null,
    val deadlines: DeadlineCenter? = null,
    private val widget: WidgetSync? = null,
) : ViewModel() {
    val deadlineBook = deadlines?.book ?: MutableStateFlow(DeadlineBook()).asStateFlow()
    private var deadlineSync: Job? = null
    private val mutableState = MutableStateFlow<SessionState>(SessionState.Preparing)
    val state = mutableState.asStateFlow()
    private val mutableNotifications = MutableStateFlow(NotificationState())
    val notifications = mutableNotifications.asStateFlow()
    private val signedIn get() = state.value as? SessionState.SignedIn
    private val sessionPersistenceLock = Mutex()
    private val accountEmailLock = Mutex()
    private var wallet: WalletStore? = null
    private var learning: LearningStore? = null
    private var announcementsRequest: Job? = null
    private var dashboardRequest: Job? = null
    private var lastAttendanceCheck: Long? = null
    private var courseStopRequest: Job? = null
    private var notificationsRequest: Job? = null
    private var feedbackRequest: Job? = null
    private var lastFeedbackCheck: Long? = null
    private var notificationsVisible = false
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
            if (cached == null) {
                widget?.activate(null)
                mutableState.value = SessionState.SignedOut()
            } else activate(cached.email, cached.session, saved = cached.saved)
        }
    }

    private suspend fun activate(email: String, session: StudySession, saved: Boolean) {
        val restored = restoreReceipts(session)
        deadlines?.activate(session.localId)
        widget?.activate(session.localId)
        wallet = WalletStore(viewModelScope, api, session, ::expireSession) { next ->
            if (isActiveSession(session)) updateSignedIn {
                it.copy(
                    balance = next.balance, coursePricing = next.coursePricing,
                    wallet = next.wallet, recharge = next.recharge,
                )
            }
        }
        learning = LearningStore(
            viewModelScope, api, session, courseCache, sessionPersistenceLock, ::expireSession,
        ) { next ->
            if (isActiveSession(session)) {
                val previous = signedIn?.learning
                if (deadlines != null && previous != null) updateDeadlines(session.localId, previous, next)
                updateSignedIn { it.copy(learning = next) }
                if (previous == null || previous.chaoxingPendingAttendance != next.chaoxingPendingAttendance ||
                    previous.chaoxingChatAttendance != next.chaoxingChatAttendance ||
                    previous.icveAttendance != next.icveAttendance
                ) updateWidget()
            }
        }
        mutableState.value = SessionState.SignedIn(
            email, session, sessionSaved = saved,
            courseTaskReceipts = restored.attempts, confirmedTaskIds = restored.confirmed,
            receiptsError = restored.error,
        )
        refreshBalance()
    }

    private data class RestoredReceipts(
        val attempts: Map<CourseTaskKey, LoadState<String>> = emptyMap(),
        val confirmed: Map<CourseTaskKey, String> = emptyMap(),
        val error: String? = null,
    )

    /**
     * Reads the receipts remembered for [session]. The last confirmed task id is reported separately
     * from the current attempt: a pending marker becomes an unconfirmed result while the previous
     * task stays openable. A read failure is reported so the page can offer a retry.
     */
    private suspend fun restoreReceipts(session: StudySession): RestoredReceipts = try {
        val attempts = mutableMapOf<CourseTaskKey, LoadState<String>>()
        val confirmed = mutableMapOf<CourseTaskKey, String>()
        tasks.restore(session).forEach { receipt ->
            val key = CourseTaskKey(receipt.page, receipt.course)
            val taskId = receipt.taskId
            if (taskId != null) confirmed[key] = taskId
            when {
                receipt.pending -> attempts[key] = LoadState.Failed(
                    ApiProblem.COURSE_TASK_UNCONFIRMED.message,
                    ApiProblem.COURSE_TASK_UNCONFIRMED,
                )
                taskId != null -> attempts[key] = LoadState.Ready(taskId)
            }
        }
        RestoredReceipts(attempts, confirmed, null)
    } catch (error: StudyApiException) {
        RestoredReceipts(error = error.message)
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
            val restored = restoreReceipts(current.session)
            updateSignedIn { state ->
                if (state.session !== current.session) state
                else state.copy(
                    courseTaskReceipts = state.courseTaskReceipts + restored.attempts,
                    confirmedTaskIds = state.confirmedTaskIds + restored.confirmed,
                    receiptsError = restored.error,
                )
            }
        }
    }

    suspend fun vaultItems(session: StudySession) = AccountSettingsApi(api, session.accessToken).vaultItems()

    fun refreshBalance(force: Boolean = false) { wallet?.refreshBalance(force) }
    fun refreshCourseEstimate(platform: LearningPlatform) { wallet?.refreshCourseEstimate(platform) }
    fun refreshWallet() { wallet?.refreshWallet() }
    fun refreshWalletLedger() { wallet?.refreshWalletLedger() }
    fun refreshWalletOrders() { wallet?.refreshWalletOrders() }
    fun loadRechargeTiers() { wallet?.loadRechargeTiers() }
    fun startRecharge(tier: RechargeTier, method: PaymentMethod) { wallet?.startRecharge(tier, method) }
    fun closeCheckout() { wallet?.closeCheckout() }
    fun redeemPoints(code: String) { wallet?.redeemPoints(code) }
    fun clearRedemptionResult() { wallet?.clearRedemptionResult() }
    suspend fun lookupOrder(number: String) = wallet?.lookupOrder(number)

    fun checkLearningAccount(account: LearningAccount) { learning?.checkAccount(account) }
    fun checkAllLearningAccounts() { LearningAccount.entries.forEach(::checkLearningAccount) }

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
    fun startQrLogin(platform: LearningPlatform, attendance: Boolean = false) {
        learning?.startQrLogin(platform, attendance)
    }
    fun signInPlatform(platform: LearningPlatform, username: String, password: String, attendance: Boolean = false) {
        learning?.signInPlatform(platform, username, password, attendance)
    }

    fun submitAttendance(
        page: LearningPage,
        courseKey: String?,
        target: AttendanceTarget,
        username: String,
        password: String,
        proof: AttendanceProof = AttendanceProof.None,
    ): Boolean = learning?.submitAttendance(page, courseKey, target, username, password, proof) == true

    /** Releases unconfirmed attendance submissions after the user checked the platform records. */
    fun dismissAttendanceSubmission(target: AttendanceTarget? = null) {
        learning?.dismissAttendanceSubmission(target)
    }

    fun loadSignShareAccounts(force: Boolean = false) { learning?.loadSignShareAccounts(force) }
    fun loadSignSharePhotoInfo(force: Boolean = false) { learning?.loadSignSharePhotoInfo(force) }
    fun selectSignShareAccount(username: String) { learning?.selectSignShareAccount(username) }
    fun setSignShareTtl(text: String) { learning?.setSignShareTtl(text) }
    fun setSignShareDynamicQr(enabled: Boolean) { learning?.setSignShareDynamicQr(enabled) }
    fun readSignSharePhoto(reader: suspend () -> SignSharePhoto) { learning?.readSignSharePhoto(reader) }
    fun setSignSharePhoto(photo: SignSharePhoto?) { learning?.setSignSharePhoto(photo) }
    fun createSignShareLink(): Boolean = learning?.createSignShareLink() == true
    fun revokeSignShareLink(): Boolean = learning?.revokeSignShareLink() == true
    fun refreshSignShareHistory() { learning?.refreshSignShareHistory() }
    fun setSignSharePolling(foreground: Boolean) { learning?.setSignSharePolling(foreground) }
    fun resetSignShare() { learning?.resetSignShare() }

    /** True while the activity still has an in-flight or unconfirmed submission. */
    fun blocksAttendance(target: AttendanceTarget): Boolean =
        signedIn?.learning?.blocksAttendance(target) == true

    fun refreshToday(force: Boolean = false) {
        val current = signedIn ?: return
        loadDashboardTasks()
        val now = SystemClock.elapsedRealtime()
        if (!force && current.learning.chaoxingPendingAttendance != LoadState.Idle &&
            lastAttendanceCheck?.let { now - it < 60_000L } == true
        ) return
        lastAttendanceCheck = now
        loadChaoxingPendingAttendance(force = true)
        loadChaoxingChatAttendance()
    }

    fun syncIcveAttendance() { learning?.loadIcveTodayAttendance() }

    private fun updateWidget() {
        val current = signedIn ?: return
        if (current.dashboardRefreshing || current.dashboardTasks.isEmpty()) return
        val learning = current.learning
        widget?.dashboard(current.session.localId, current.dashboardTasks, TodayAttendance(
            learning.chaoxingPendingAttendance, learning.chaoxingChatAttendance, learning.icveAttendance,
        ))
    }

    fun loadDashboardTasks() {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (dashboardRequest?.isActive == true) return

        updateSignedIn { state ->
            // Keep every group that already loaded: a refresh must not blank the list the user is
            // reading. Groups without data show their own loading state.
            val next = DashboardTaskSource.entries.associateWith { source ->
                state.dashboardTasks[source]?.takeIf { it is LoadState.Ready } ?: LoadState.Loading
            }
            state.copy(dashboardTasks = next, dashboardRefreshing = true)
        }
        dashboardRequest = viewModelScope.launch {
            try {
                coroutineScope {
                    DashboardTaskSource.entries.forEach { source ->
                        launch {
                            loadAuthenticated({ api.dashboardTasks(current.session.accessToken, source) }) { state, tasks ->
                                state.copy(dashboardTasks = state.dashboardTasks + (source to tasks))
                            }
                        }
                    }
                }
            } finally {
                updateSignedIn { state -> state.copy(dashboardRefreshing = false) }
            }
            // 任务状态刷新后立刻对一次通知：完成状态以主站任务记录为准。
            updateWidget()
            refreshNotifications()
        }
    }

    fun setNotificationsVisible(visible: Boolean) {
        notificationsVisible = visible
        if (visible) refreshNotifications()
    }

    fun refreshInbox(force: Boolean = false) {
        if (force) refreshDeadlines(force = true)
        refreshNotifications()
        refreshFeedback(force)
        if (force) {
            loadDashboardTasks()
            refreshBalance(force = true)
        }
    }

    // The feedback list can include images. Avoid fetching it on every task refresh.
    private fun refreshFeedback(force: Boolean) {
        val session = signedIn?.session ?: return
        if (feedbackRequest?.isActive == true) return
        val now = SystemClock.elapsedRealtime()
        if (!force && lastFeedbackCheck?.let { now - it < 15 * 60_000L } == true) return
        lastFeedbackCheck = now
        feedbackRequest = viewModelScope.launch {
            mutableNotifications.update { it.copy(repliesLoading = true, repliesError = null) }
            try {
                val records = AccountServicesApi(api, session.accessToken).feedbackRecords()
                val messages = feedbackMessages(records.items)
                if (isActiveSession(session)) mutableNotifications.update {
                    it.copy(replies = messages, repliesLoading = false)
                }
            } catch (error: StudyApiException) {
                if (error.problem == ApiProblem.SESSION_EXPIRED) return@launch expireSession(session)
                if (isActiveSession(session)) mutableNotifications.update {
                    it.copy(repliesLoading = false, repliesError = "反馈回复暂时无法刷新。")
                }
            }
        }
    }

    private fun updateDeadlines(owner: String, old: LearningState, next: LearningState) {
        val center = deadlines ?: return
        for (platform in LearningPlatform.entries) {
            val catalog = next.catalog(platform)
            if (catalog === old.catalog(platform)) continue
            if (catalog is LoadState.Ready) {
                center.catalog(owner, platform, catalog.value, platform in next.cachedCatalogs)
            } else if (catalog == LoadState.Idle ||
                (catalog as? LoadState.Failed)?.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED
            ) center.invalidate(owner, platform)
        }
        val detail = next.detail ?: return
        if (detail === old.detail || detail.page.attendance) return
        val lessons = (detail.content as? LoadState.Ready)?.value as? CourseContent.Lessons ?: return
        lessons.entries.allLessonsFinished()?.let {
            center.lessons(owner, detail.page.platform, detail.courseKey, it)
        }
    }

    private fun refreshDeadlines(force: Boolean = false) {
        val session = signedIn?.session ?: return
        val center = deadlines ?: return
        if (deadlineSync?.isActive == true) return
        deadlineSync = viewModelScope.launch {
            center.sync(session, force = force)
            if (isActiveSession(session)) center.rollover(session.localId)
        }
    }

    /** 权限和本地历史独立于网络请求，离线时也可以打开通知设置。 */
    fun refreshNotifications() {
        val current = signedIn ?: return
        if (notificationsVisible) refreshDeadlines()
        val center = notificationCenter ?: return
        if (notificationsVisible) refreshFeedback(force = false)
        mutableNotifications.update {
            it.copy(
                systemNotificationsEnabled = center.systemNotificationsEnabled(),
                needsPermission = center.needsPermissionRequest(),
            )
        }
        if (notificationsRequest?.isActive == true) return
        val owner = current.session.localId
        notificationsRequest = viewModelScope.launch {
            mutableNotifications.update { it.copy(loading = true, error = null) }
            try {
                if (notifications.value.items.isEmpty()) reloadNotifications(current, loading = true)
                val pending = center.sync(current.session, owner, completionReports(current))
                reloadNotifications(current)
                if (pending.isNotEmpty() && notifications.value.banner == null) showNextBanner(current)
            } catch (error: CancellationException) {
                throw error
            } catch (error: StudyApiException) {
                val message = if (error.httpStatus == 404) "主站暂未开放消息服务，请稍后重试。" else error.message
                notificationError(current, message)
            } catch (_: Exception) {
                notificationError(current, ApiProblem.NETWORK.message)
            }
        }
    }

    private fun notificationError(current: SessionState.SignedIn, message: String) {
        if (isActiveSession(current.session)) {
            mutableNotifications.update { it.copy(loading = false, error = message) }
        }
    }

    private suspend fun showNextBanner(current: SessionState.SignedIn) {
        val next = notificationCenter?.nextBanner(current.session.localId) {
            notificationsVisible && isActiveSession(current.session) && notifications.value.banner == null
        } ?: return
        if (isActiveSession(current.session)) mutableNotifications.update { it.copy(banner = next) }
    }

    /** 标记一条通知已读，并同步到主站。 */
    fun markNotificationRead(id: Long) {
        val current = signedIn ?: return
        val center = notificationCenter ?: return
        if (id <= 0) return
        viewModelScope.launch {
            try {
                center.markRead(current.session, current.session.localId, id)
                reloadNotifications(current)
            } catch (error: StudyApiException) {
                notificationError(current, error.message)
            }
        }
    }

    /** 一键全部已读，并同步到主站。 */
    fun markAllNotificationsRead() {
        val current = signedIn ?: return
        val center = notificationCenter ?: return
        viewModelScope.launch {
            try {
                center.markAllRead(current.session, current.session.localId)
                reloadNotifications(current)
            } catch (error: StudyApiException) {
                notificationError(current, error.message)
            }
        }
    }

    fun dismissNotificationBanner() {
        mutableNotifications.update { it.copy(banner = null) }
    }

    private suspend fun reloadNotifications(state: SessionState.SignedIn, loading: Boolean = false) {
        val center = notificationCenter ?: return
        val owner = state.session.localId
        val items = center.list(owner)
        if (!isActiveSession(state.session)) return
        mutableNotifications.update {
            it.copy(
                items = items,
                unreadCount = items.count { item -> item.unread },
                banner = it.banner?.takeIf { banner -> items.any { item -> item.id == banner.id && item.unread } },
                loading = loading,
                error = null,
                systemNotificationsEnabled = center.systemNotificationsEnabled(),
                needsPermission = center.needsPermissionRequest(),
            )
        }
    }

    /**
     * 客户端看到已经完成的任务，用于补全主站记录里缺失的课程名。
     *
     * 主站会再核对一次任务实际状态，未完成的任务不会生成通知。
     */
    private fun completionReports(state: SessionState.SignedIn): List<TaskCompletion> =
        state.dashboardTasks.values
            .mapNotNull { (it as? LoadState.Ready)?.value }
            .flatten()
            .filter {
                it.status == DashboardTaskStatus.COMPLETED &&
                    it.id != null &&
                    it.source != DashboardTaskSource.CHAOXING_ATTENDANCE
            }
            .mapNotNull { task ->
                val id = task.id ?: return@mapNotNull null
                val name = courseNameOf(state, task) ?: return@mapNotNull null
                TaskCompletion(task.source, id, name, task.courseId.orEmpty())
            }

    private fun courseNameOf(state: SessionState.SignedIn, task: DashboardTask): String? {
        val page = LearningPage.forName(task.source.page.name)
        val courseId = task.courseId
        if (page != null && !courseId.isNullOrBlank()) {
            state.learning.course(page.platform, courseId)?.title
                ?.takeIf(String::isNotBlank)
                ?.let { return it }
        }
        return task.title.takeIf { it.isNotBlank() && it != task.source.title }
    }

    fun loadTaskLogs(source: DashboardTaskSource, taskId: String, more: Boolean = false, afterCurrent: Boolean = false) {
        val session = signedIn?.session ?: return
        logs.load(session, source, taskId, more, afterCurrent)
    }

    fun startCourseTask(key: CourseTaskKey, options: CourseTaskOptions) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (key.page.attendance || courseTaskCreationRequests[key]?.isActive == true ||
            key.page.platform in current.learning.cachedCatalogs || current.hasActiveCourseTask(key)
        ) return
        if (current.learning.course(key.page.platform, key.courseKey) == null) return
        val courseId = current.platformCourseId(key)
        if (courseId.isNullOrBlank()) return
        val detail = current.learning.detail
        if (detail?.page != key.page || detail.courseKey != key.courseKey) return
        val lessons = (detail.content as? LoadState.Ready)?.value as? CourseContent.Lessons ?: return
        if (!lessons.allowsRange(options.range)) return
        val previous = current.courseTaskReceipts[key] as? LoadState.Failed
        if (previous?.problem == ApiProblem.COURSE_TASK_UNCONFIRMED) return

        updateSignedIn { it.copy(courseTaskReceipts = it.courseTaskReceipts + (key to LoadState.Loading)) }
        courseTaskCreationRequests[key] = viewModelScope.launch {
            loadAuthenticated({
                tasks.start(current.session, key.page, key.courseKey, courseId, options)
            }) { state, result ->
                // A confirmed id is kept even when the attempt later fails or the write did not
                // persist, so the previous task stays reachable through its own entry point.
                val confirmed = if (result is LoadState.Ready) {
                    state.confirmedTaskIds + (key to result.value)
                } else {
                    state.confirmedTaskIds
                }
                state.copy(courseTaskReceipts = state.courseTaskReceipts + (key to result), confirmedTaskIds = confirmed)
            }
            if (!isActiveSession(current.session)) return@launch
            val failure = signedIn?.courseTaskReceipts?.get(key) as? LoadState.Failed
            if (failure?.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED) {
                updateSignedIn { it.copy(courseTaskReceipts = it.courseTaskReceipts - key) }
                learning?.invalidatePlatform(key.page.platform, failure)
            }
        }
    }

    fun reviewCourseTasks(key: CourseTaskKey) {
        val current = signedIn ?: return
        val failure = current.courseTaskReceipts[key] as? LoadState.Failed ?: return
        if (failure.problem != ApiProblem.COURSE_TASK_UNCONFIRMED || key.page.attendance) return
        val source = DashboardTaskSource.entries.firstOrNull { it.page == key.page.page } ?: return
        val id = current.platformCourseId(key)?.takeIf(String::isNotBlank) ?: return
        val request = CourseTaskReview(key, id, current.confirmedTaskIds[key])
        updateSignedIn { it.copy(taskReview = request) }
        viewModelScope.launch {
            loadAuthenticated({ api.dashboardTasks(current.session.accessToken, source) }) { state, result ->
                // A late response for a previous visit must never unlock a new attempt.
                if (state.taskReview !== request || state.courseTaskReceipts[key] !== failure) state
                else state.copy(
                    taskReview = request.copy(records = result),
                    dashboardTasks = if (result is LoadState.Ready) state.dashboardTasks + (source to result)
                        else state.dashboardTasks,
                )
            }
        }
    }

    fun closeTaskReview(key: CourseTaskKey) {
        updateSignedIn { if (it.taskReview?.key == key) it.copy(taskReview = null) else it }
    }

    fun dismissCourseTaskFailure(
        key: CourseTaskKey,
        problem: ApiProblem,
        existingId: String? = null,
        onResolved: () -> Unit = {},
    ) {
        val current = signedIn ?: return
        val failure = current.courseTaskReceipts[key] as? LoadState.Failed ?: return
        if (failure.problem != problem || courseTaskCreationRequests[key]?.isActive == true) return
        if (problem == ApiProblem.COURSE_TASK_UNCONFIRMED) {
            val review = current.taskReview?.takeIf { it.key == key && it.courseId == current.platformCourseId(key) }
                ?: return
            if (existingId == null && !review.canDismiss) return
            if (existingId != null && existingId !in review.candidates) return
            closeTaskReview(key)
        } else if (existingId != null) return
        courseTaskCreationRequests[key] = viewModelScope.launch {
            if (problem == ApiProblem.COURSE_TASK_UNCONFIRMED) {
                try {
                    if (existingId == null) tasks.dismiss(current.session, key.page, key.courseKey)
                    else tasks.confirmReviewed(current.session, key.page, key.courseKey, existingId)
                } catch (error: StudyApiException) {
                    if (isActiveSession(current.session)) updateSignedIn {
                        val failed = failure.copy(message = error.message)
                        it.copy(
                            courseTaskReceipts = it.courseTaskReceipts + (key to failed),
                            taskReview = current.taskReview?.copy(records = LoadState.Failed(error.message, error.problem)),
                        )
                    }
                    return@launch
                }
            }
            if (!isActiveSession(current.session)) return@launch
            updateSignedIn {
                // Dismissing the attempt state never loses a task the server already created.
                val confirmed = existingId ?: it.confirmedTaskIds[key]
                val receipts = if (confirmed != null) {
                    it.courseTaskReceipts + (key to LoadState.Ready(confirmed))
                } else {
                    it.courseTaskReceipts - key
                }
                it.copy(
                    courseTaskReceipts = receipts,
                    confirmedTaskIds = if (existingId != null) it.confirmedTaskIds + (key to existingId)
                        else it.confirmedTaskIds,
                )
            }
            onResolved()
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
                    result.problem in setOf(
                        ApiProblem.NETWORK, ApiProblem.SERVER, ApiProblem.INVALID_RESPONSE,
                        ApiProblem.UNCONFIRMED_WRITE,
                    )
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
        widget?.activate(null)
        mutableState.value = SessionState.Preparing
        wallet?.cancel()
        wallet = null
        learning?.cancel()
        learning = null
        announcementsRequest?.cancel()
        dashboardRequest?.cancel()
        lastAttendanceCheck = null
        notificationsRequest?.cancel()
        deadlineSync?.cancel()
        deadlineSync = null
        deadlines?.clear(current.session.localId)
        feedbackRequest?.cancel()
        feedbackRequest = null
        lastFeedbackCheck = null
        notificationsVisible = false
        mutableNotifications.value = NotificationState()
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
            notificationCenter?.clearSystemNotifications()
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
