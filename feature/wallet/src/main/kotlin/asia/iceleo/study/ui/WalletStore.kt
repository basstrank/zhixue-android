package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.CoursePricing
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.PaymentMethod
import asia.iceleo.study.data.PointsEntry
import asia.iceleo.study.data.RechargeCheckout
import asia.iceleo.study.data.RechargeOrder
import asia.iceleo.study.data.RechargeTier
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.canPayOnline
import asia.iceleo.study.data.coursePricing
import asia.iceleo.study.data.createRecharge
import asia.iceleo.study.data.paymentMethods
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
    val coursePricing: LoadState<CoursePricing> = LoadState.Idle,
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
    val methods: LoadState<List<PaymentMethod>> = LoadState.Idle,
    val checkout: LoadState<RechargeCheckout> = LoadState.Idle,
) {
    fun acceptsCode(code: String): Boolean =
        redemption == LoadState.Idle && code.isNotBlank() && checkout != LoadState.Loading

    fun canCreate(tier: RechargeTier, method: PaymentMethod): Boolean =
        checkout == LoadState.Idle && redemption != LoadState.Loading && tier.canPayOnline &&
            tier in (tiers as? LoadState.Ready)?.value.orEmpty() &&
            method in (methods as? LoadState.Ready)?.value.orEmpty()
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
    private var pricingRequest: Job? = null
    private var ledgerRequest: Job? = null
    private var ordersRequest: Job? = null
    private var orderLookup: Job? = null
    private var tiersRequest: Job? = null
    private var methodsRequest: Job? = null
    private var checkoutRequest: Job? = null
    private var redemptionRequest: Job? = null

    fun refreshBalance(force: Boolean = false) {
        balanceRequest = load(balanceRequest, force, api::balance) { copy(balance = it) }
    }

    fun refreshCourseEstimate(platform: LearningPlatform) {
        refreshBalance(force = true)
        pricingRequest = load(pricingRequest, force = true, request = { api.coursePricing(it, platform) }) {
            copy(coursePricing = it)
        }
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
            api.rechargeOrder(session.accessToken, number)
        } finally {
            if (orderLookup === lookup) orderLookup = null
        }
    }

    fun loadRechargeTiers() {
        tiersRequest = load(tiersRequest, request = api::rechargeTiers) {
            copy(recharge = recharge.copy(tiers = it))
        }
        methodsRequest = load(methodsRequest, request = api::paymentMethods) {
            copy(recharge = recharge.copy(methods = it))
        }
    }

    fun startRecharge(tier: RechargeTier, method: PaymentMethod) {
        if (!state.recharge.canCreate(tier, method)) return
        checkoutRequest = load(
            previous = checkoutRequest,
            request = { token -> api.createRecharge(token, tier, method) },
            onResult = { refreshWalletOrders(force = true) },
        ) { copy(recharge = recharge.copy(checkout = it)) }
    }

    fun closeCheckout() {
        if (cancelled || state.recharge.checkout == LoadState.Loading) return
        publish(state.copy(recharge = state.recharge.copy(checkout = LoadState.Idle)))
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
        pricingRequest?.cancel()
        ledgerRequest?.cancel()
        ordersRequest?.cancel()
        orderLookup?.cancel()
        tiersRequest?.cancel()
        methodsRequest?.cancel()
        checkoutRequest?.cancel()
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
