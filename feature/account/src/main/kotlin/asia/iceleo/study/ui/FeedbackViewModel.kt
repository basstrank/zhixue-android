package asia.iceleo.study.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import asia.iceleo.study.data.AccountServicesApi
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudyUpload
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface FeedbackSubmission {
    data object Idle : FeedbackSubmission
    data object Sending : FeedbackSubmission
    data object AwaitingConfirmation : FeedbackSubmission
    data object Confirmed : FeedbackSubmission
    data object Unconfirmed : FeedbackSubmission
    data class Rejected(val problem: ApiProblem) : FeedbackSubmission
}

internal data class FeedbackReceipt(val sessionKey: String, val submission: FeedbackSubmission)

internal fun feedbackSessionKey(accessToken: String): String = Base64.getEncoder().encodeToString(
    MessageDigest.getInstance("SHA-256").digest(accessToken.toByteArray(Charsets.UTF_8)),
)

internal class FeedbackViewModel(private val savedState: SavedStateHandle) : ViewModel() {
    private val mutableReceipt = MutableStateFlow<FeedbackReceipt?>(null)
    val receipt = mutableReceipt.asStateFlow()
    private var request: Job? = null

    fun bind(sessionKey: String) {
        if (receipt.value?.sessionKey == sessionKey) return
        request?.cancel()
        val restored = if (savedState.get<String>(SESSION_KEY) == sessionKey) {
            when (savedState.get<String>(SUBMISSION_KEY)) {
                "pending" -> FeedbackSubmission.Unconfirmed
                "confirmed" -> FeedbackSubmission.Confirmed
                else -> FeedbackSubmission.Idle
            }
        } else FeedbackSubmission.Idle
        saveReceipt(sessionKey, restored)
    }

    fun submit(
        sessionKey: String,
        service: AccountServicesApi,
        content: String,
        suggestion: String,
        attachments: List<StudyUpload>,
    ) {
        val current = receipt.value ?: return
        if (current.sessionKey != sessionKey ||
            (current.submission != FeedbackSubmission.Idle && current.submission !is FeedbackSubmission.Rejected)
        ) return
        val attempt = saveReceipt(sessionKey, FeedbackSubmission.Sending)
        request = viewModelScope.launch {
            try {
                service.submitFeedback(content, suggestion, attachments) {
                    viewModelScope.launch {
                        if (receipt.value === attempt) {
                            saveReceipt(sessionKey, FeedbackSubmission.AwaitingConfirmation)
                        }
                    }
                }
                ensureActive()
                saveReceipt(sessionKey, FeedbackSubmission.Confirmed)
            } catch (error: StudyApiException) {
                ensureActive()
                val result = when (error.problem) {
                    ApiProblem.OFFLINE, ApiProblem.NETWORK, ApiProblem.SERVER, ApiProblem.INVALID_RESPONSE,
                    ApiProblem.RESPONSE_TOO_LARGE, ApiProblem.UNCONFIRMED_WRITE -> FeedbackSubmission.Unconfirmed
                    else -> FeedbackSubmission.Rejected(error.problem)
                }
                saveReceipt(sessionKey, result)
            }
        }
    }

    fun dismiss(sessionKey: String) {
        val current = receipt.value ?: return
        if (current.sessionKey != sessionKey) return
        when (current.submission) {
            FeedbackSubmission.Sending, FeedbackSubmission.AwaitingConfirmation -> Unit
            else -> saveReceipt(sessionKey, FeedbackSubmission.Idle)
        }
    }

    private fun saveReceipt(sessionKey: String, submission: FeedbackSubmission): FeedbackReceipt {
        val persisted = when (submission) {
            FeedbackSubmission.Sending, FeedbackSubmission.AwaitingConfirmation, FeedbackSubmission.Unconfirmed -> "pending"
            FeedbackSubmission.Confirmed -> "confirmed"
            else -> null
        }
        savedState[SESSION_KEY] = if (persisted != null) sessionKey else null
        savedState[SUBMISSION_KEY] = persisted
        val updated = FeedbackReceipt(sessionKey, submission)
        mutableReceipt.value = updated
        return updated
    }

    private companion object {
        const val SESSION_KEY = "feedback.session"
        const val SUBMISSION_KEY = "feedback.submission"
    }
}
