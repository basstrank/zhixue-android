package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.PointsEntry
import asia.iceleo.study.data.RechargeOrder
import asia.iceleo.study.data.RechargeTier
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import java.math.BigDecimal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

data class WalletState(
    val balance: LoadState<String> = LoadState.Loading,
    val wallet: WalletHistory = WalletHistory(),
    val recharge: RechargeState = RechargeState(),
)

data class WalletHistory(
    val ledger: LoadState<List<PointsEntry>> = LoadState.Idle,
    val orders: LoadState<List<RechargeOrder>> = LoadState.Idle,
)

data class RechargeState(
    val tiers: LoadState<List<RechargeTier>> = LoadState.Idle,
    val redemption: LoadState<BigDecimal> = LoadState.Idle,
) {
    fun acceptsCode(code: String): Boolean = redemption == LoadState.Idle && code.isNotBlank()
}

class WalletStore(
    private val scope: CoroutineScope,
    private val api: StudyApi,
    private val session: StudySession,
    private val onSessionExpired: (StudySession) -> Unit,
    private val update: (WalletState) -> Unit,
) {
    private var state = WalletState()
    private var cancelled = false
    private var balanceRequest: Job? = null
    private var ledgerRequest: Job? = null
    private var ordersRequest: Job? = null
    private var orderLookup: Job? = null
    private var tiersRequest: Job? = null
    private var redemptionRequest: Job? = null

    fun refreshBalance(force: Boolean = false) {
        balanceRequest = load(balanceRequest, force, api::balance) { copy(balance = it) }
    }

    fun refreshWallet() {
        refreshWalletLedger(force = true)
        refreshWalletOrders(force = true)
    }

    fun refreshWalletLedger(force: Boolean = false) {
        ledgerRequest = load(ledgerRequest, force, api::pointsLedger) {
            copy(wallet = wallet.copy(ledger = it))
        }
    }

    fun refreshWalletOrders(force: Boolean = false) {
        ordersRequest = load(ordersRequest, force, api::rechargeOrders) {
            copy(wallet = wallet.copy(orders = it))
        }
    }

    suspend fun lookupOrder(number: String): RechargeOrder? = coroutineScope {
        if (cancelled || number.isBlank()) return@coroutineScope null
        val lookup = coroutineContext.job
        orderLookup?.cancel()
        orderLookup = lookup
        try {
            val orders = api.rechargeOrders(session.accessToken)
            orders.firstOrNull { it.number == number }
        } finally {
            if (orderLookup === lookup) orderLookup = null
        }
    }

    fun loadRechargeTiers() {
        tiersRequest = load(tiersRequest, request = api::rechargeTiers) {
            copy(recharge = recharge.copy(tiers = it))
        }
    }

    fun redeemPoints(code: String) {
        if (!state.recharge.acceptsCode(code)) return
        redemptionRequest = load(
            previous = redemptionRequest,
            request = { token -> api.redeemPoints(token, code.trim()) },
            onResult = { result ->
                if (result is LoadState.Ready ||
                    (result is LoadState.Failed && result.problem == ApiProblem.REDEMPTION_UNCONFIRMED)
                ) {
                    refreshBalance(force = true)
                    refreshWalletLedger(force = true)
                }
            },
        ) { copy(recharge = recharge.copy(redemption = it)) }
    }

    fun clearRedemptionResult() {
        if (cancelled || redemptionRequest?.isActive == true) return
        publish(state.copy(recharge = state.recharge.copy(redemption = LoadState.Idle)))
    }

    fun cancel() {
        cancelled = true
        balanceRequest?.cancel()
        ledgerRequest?.cancel()
        ordersRequest?.cancel()
        orderLookup?.cancel()
        tiersRequest?.cancel()
        redemptionRequest?.cancel()
    }

    private fun <T> load(
        previous: Job?,
        force: Boolean = false,
        request: suspend (String) -> T,
        onResult: (LoadState<T>) -> Unit = {},
        reduce: WalletState.(LoadState<T>) -> WalletState,
    ): Job? {
        if (cancelled || !scope.isActive || (!force && previous?.isActive == true)) return previous
        previous?.cancel()
        publish(state.reduce(LoadState.Loading))
        return scope.launch {
            val result = try {
                LoadState.Ready(request(session.accessToken))
            } catch (error: StudyApiException) {
                ensureActive()
                if (error.problem == ApiProblem.SESSION_EXPIRED) {
                    onSessionExpired(session)
                    return@launch
                }
                LoadState.Failed(error.message, error.problem)
            }
            ensureActive()
            publish(state.reduce(result))
            onResult(result)
        }
    }

    private fun publish(next: WalletState) {
        state = next
        update(next)
    }
}
