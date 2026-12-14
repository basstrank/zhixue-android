package asia.iceleo.study.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.StudyApiException

class AccountData<T> {
    var version by mutableStateOf(0)
        private set
    var value by mutableStateOf<LoadState<T>>(LoadState.Loading)

    fun reload() {
        value = LoadState.Loading
        version++
    }

    fun update(change: (T) -> T) {
        val current = value as? LoadState.Ready ?: return
        value = LoadState.Ready(change(current.value))
    }
}

@Composable
fun <T> rememberAccountData(onSessionExpired: () -> Unit, load: suspend () -> T): AccountData<T> {
    val state = remember { AccountData<T>() }
    val expire by rememberUpdatedState(onSessionExpired)
    val request by rememberUpdatedState(load)
    LaunchedEffect(state.version) {
        state.value = try {
            LoadState.Ready(request())
        } catch (error: StudyApiException) {
            if (error.problem == ApiProblem.SESSION_EXPIRED) expire()
            LoadState.Failed(error.problem.message, error.problem)
        }
    }
    return state
}

@Composable
fun <T> AccountDataContent(state: AccountData<T>, showRetry: Boolean = true, content: @Composable (T) -> Unit) {
    when (val value = state.value) {
        LoadState.Idle, LoadState.Loading -> CircularProgressIndicator(Modifier.size(24.dp))
        is LoadState.Failed -> {
            Text(value.message, color = MaterialTheme.colorScheme.error)
            if (showRetry) TextButton(onClick = state::reload) { Text("重试") }
        }
        is LoadState.Ready -> content(value.value)
    }
}
