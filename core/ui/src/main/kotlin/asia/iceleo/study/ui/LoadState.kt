package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem

sealed interface LoadState<out T> {
    data object Idle : LoadState<Nothing>
    data object Loading : LoadState<Nothing>
    data class Ready<T>(val value: T) : LoadState<T>
    data class Failed(val message: String, val problem: ApiProblem? = null) : LoadState<Nothing>
}
