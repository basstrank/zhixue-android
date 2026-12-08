package asia.iceleo.study.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import asia.iceleo.study.data.Announcement
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import kotlinx.coroutines.Job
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
    ) : SessionState
}

internal class StudyViewModel : ViewModel() {
    private val api = StudyApi()
    private val mutableState = MutableStateFlow<SessionState>(SessionState.SignedOut())
    val state = mutableState.asStateFlow()

    private var balanceRequest: Job? = null
    private var announcementsRequest: Job? = null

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

    fun refreshBalance() {
        val session = (mutableState.value as? SessionState.SignedIn)?.session ?: return
        if (balanceRequest?.isActive == true) return
        updateSignedIn { it.copy(balance = LoadState.Loading) }
        balanceRequest = viewModelScope.launch {
            try {
                val balance = api.balance(session.accessToken)
                updateSignedIn { it.copy(balance = LoadState.Ready(balance)) }
            } catch (exception: StudyApiException) {
                if (exception.problem == ApiProblem.SESSION_EXPIRED) {
                    signOut(exception.message)
                } else {
                    updateSignedIn {
                        it.copy(balance = LoadState.Failed(exception.problem.message))
                    }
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

    fun signOut(message: String? = null) {
        val current = mutableState.value as? SessionState.SignedIn ?: return
        balanceRequest?.cancel()
        announcementsRequest?.cancel()
        mutableState.value = SessionState.SignedOut(email = current.email, message = message)
    }

    private fun updateSignedIn(update: (SessionState.SignedIn) -> SessionState.SignedIn) {
        mutableState.update { current ->
            if (current is SessionState.SignedIn) update(current) else current
        }
    }
}
