package asia.iceleo.study.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import asia.iceleo.study.data.Announcement
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.PointsEntry
import asia.iceleo.study.data.RechargeOrder
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal sealed interface LoadState<out T> {
    data object Idle : LoadState<Nothing>
    data object Loading : LoadState<Nothing>
    data class Ready<T>(val value: T) : LoadState<T>
    data class Failed(val message: String) : LoadState<Nothing>
}

internal sealed interface SessionState {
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
    ) : SessionState
}

internal data class WalletHistory(
    val ledger: LoadState<List<PointsEntry>> = LoadState.Idle,
    val orders: LoadState<List<RechargeOrder>> = LoadState.Idle,
)

internal data class LearningState(
    val catalogs: Map<LearningPlatform, LoadState<List<CourseEntry>>> = emptyMap(),
    val chaoxingAttendance: LoadState<List<AttendanceEntry>> = LoadState.Idle,
    val detail: CourseDetail? = null,
) {
    fun catalog(platform: LearningPlatform): LoadState<List<CourseEntry>> =
        catalogs[platform] ?: LoadState.Idle

    fun course(platform: LearningPlatform, key: String): CourseEntry? =
        (catalog(platform) as? LoadState.Ready)?.value?.firstOrNull { it.detailKey == key }
}

internal data class CourseDetail(
    val page: LearningPage,
    val courseKey: String,
    val content: LoadState<CourseContent>,
)

internal class StudyViewModel : ViewModel() {
    private val api = StudyApi()
    private val mutableState = MutableStateFlow<SessionState>(SessionState.SignedOut())
    val state = mutableState.asStateFlow()

    private var balanceRequest: Job? = null
    private var announcementsRequest: Job? = null
    private var walletRequest: Job? = null
    private val catalogRequests = mutableMapOf<LearningPlatform, Job>()
    private var chaoxingAttendanceRequest: Job? = null
    private var courseRequest: Job? = null

    fun signIn(email: String, password: String) {
        val current = mutableState.value as? SessionState.SignedOut ?: return
        if (current.busy) return
        mutableState.value = SessionState.SignedOut(email = email, busy = true)
        viewModelScope.launch {
            try {
                val session = api.signIn(email, password)
                mutableState.value = SessionState.SignedIn(email, session)
                refreshBalance()
            } catch (exception: StudyApiException) {
                mutableState.value = SessionState.SignedOut(email, message = exception.message)
            }
        }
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
        val current = mutableState.value as? SessionState.SignedIn ?: return
        walletRequest?.cancel()
        updateSignedIn { it.copy(wallet = WalletHistory(LoadState.Loading, LoadState.Loading)) }
        walletRequest = viewModelScope.launch {
            launch {
                loadAuthenticated({ api.pointsLedger(current.session.accessToken) }) { state, ledger ->
                    state.copy(wallet = state.wallet.copy(ledger = ledger))
                }
            }
            launch {
                loadAuthenticated({ api.rechargeOrders(current.session.accessToken) }) { state, orders ->
                    state.copy(wallet = state.wallet.copy(orders = orders))
                }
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

    fun loadCourses(platform: LearningPlatform, force: Boolean = false) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (catalogRequests[platform]?.isActive == true ||
            (!force && current.learning.catalog(platform) != LoadState.Idle)
        ) return

        updateSignedIn { it.withCatalog(platform, LoadState.Loading) }
        catalogRequests[platform] = viewModelScope.launch {
            loadAuthenticated({ api.courses(current.session.accessToken, platform) }) { state, result ->
                state.withCatalog(platform, result)
            }
        }
    }

    fun loadChaoxingAttendance(force: Boolean = false) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        if (chaoxingAttendanceRequest?.isActive == true ||
            (!force && current.learning.chaoxingAttendance != LoadState.Idle)
        ) return

        updateSignedIn { it.copy(learning = it.learning.copy(chaoxingAttendance = LoadState.Loading)) }
        chaoxingAttendanceRequest = viewModelScope.launch {
            loadAuthenticated({ api.chaoxingAttendance(current.session.accessToken) }) { state, result ->
                state.copy(learning = state.learning.copy(chaoxingAttendance = result))
            }
        }
    }

    fun loadCourseDetail(page: LearningPage, key: String) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        val course = current.learning.course(page.platform, key) ?: return
        val loading = CourseDetail(page, key, LoadState.Loading)
        if (courseRequest?.isActive == true && current.learning.detail == loading) return
        courseRequest?.cancel()
        updateSignedIn { it.copy(learning = it.learning.copy(detail = loading)) }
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
            ) { state, result ->
                state.copy(learning = state.learning.copy(detail = loading.copy(content = result)))
            }
        }
    }

    fun signOut(message: String? = null) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        balanceRequest?.cancel()
        announcementsRequest?.cancel()
        walletRequest?.cancel()
        catalogRequests.values.forEach { it.cancel() }
        catalogRequests.clear()
        chaoxingAttendanceRequest?.cancel()
        courseRequest?.cancel()
        mutableState.value = SessionState.SignedOut(email = current.email, message = message)
    }

    private suspend fun <T> loadAuthenticated(
        request: suspend () -> T,
        apply: (SessionState.SignedIn, LoadState<T>) -> SessionState.SignedIn,
    ) {
        val result = try {
            LoadState.Ready(request())
        } catch (exception: StudyApiException) {
            currentCoroutineContext().ensureActive()
            if (exception.problem == ApiProblem.SESSION_EXPIRED) {
                signOut(exception.message)
                return
            }
            LoadState.Failed(exception.problem.message)
        }
        currentCoroutineContext().ensureActive()
        updateSignedIn { apply(it, result) }
    }

    private fun updateSignedIn(update: (SessionState.SignedIn) -> SessionState.SignedIn) {
        mutableState.update { current ->
            if (current is SessionState.SignedIn) update(current) else current
        }
    }
}

private fun SessionState.SignedIn.withCatalog(platform: LearningPlatform, state: LoadState<List<CourseEntry>>) =
    copy(learning = learning.copy(catalogs = learning.catalogs + (platform to state)))
