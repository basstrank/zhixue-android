package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.PointsEntry
import asia.iceleo.study.data.RechargeCheckout
import asia.iceleo.study.data.RechargeOrder
import asia.iceleo.study.data.StudyApiException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

@Composable
fun WalletScreen(
    balance: LoadState<String>,
    history: WalletHistory,
    refresh: () -> Unit,
    openRecharge: () -> Unit,
    lookupOrder: (suspend (String) -> RechargeOrder?)? = null,
    onSessionExpired: () -> Unit = {},
    retryLedger: () -> Unit = refresh,
    retryOrders: () -> Unit = refresh,
    ordersTab: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
) {
    var showOrders by ordersTab
    var selectedOrder by remember { mutableStateOf<RechargeOrder?>(null) }
    var refreshedOrders by remember(history.orders) { mutableStateOf(emptyMap<String, RechargeOrder>()) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { BalanceCard(balance, refresh, "充值与兑换", openRecharge) }
            item {
                Surface(shape = MaterialTheme.shapes.medium) {
                    TabRow(selectedTabIndex = if (showOrders) 1 else 0, divider = {}) {
                        Tab(selected = !showOrders, onClick = { showOrders = false }, text = { Text("账变明细") })
                        Tab(selected = showOrders, onClick = { showOrders = true }, text = { Text("充值记录") })
                    }
                }
            }
            if (showOrders) {
                historyItems(history.orders, "还没有充值记录", retryOrders) { order ->
                    val shown = refreshedOrders[order.number] ?: order
                    RechargeRow(shown) { selectedOrder = shown }
                }
            } else {
                historyItems(history.ledger, "还没有账变记录", retryLedger) { PointsRow(it) }
            }
        }
    }
    selectedOrder?.let { order ->
        RechargeOrderDialog(
            initialOrder = order,
            lookupOrder = lookupOrder,
            onOrderUpdated = { updated -> refreshedOrders = refreshedOrders + (updated.number to updated) },
            onPaid = refresh,
            onSessionExpired = onSessionExpired,
            onDismiss = { selectedOrder = null },
        )
    }
}

private fun <T> LazyListScope.historyItems(
    state: LoadState<List<T>>,
    emptyMessage: String,
    retry: () -> Unit,
    row: @Composable (T) -> Unit,
) {
    when (state) {
        LoadState.Idle, LoadState.Loading -> item {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                LoadingMessage("正在读取记录")
            }
        }
        is LoadState.Failed -> item {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(state.message, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = retry) { Text("重试") }
            }
        }
        is LoadState.Ready -> if (state.value.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(emptyMessage, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            items(state.value) { row(it) }
        }
    }
}

@Composable
private fun PointsRow(entry: PointsEntry) {
    val positive = entry.change.signum() > 0
    val change = (if (positive) "+" else "") + entry.change.toPlainString()
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(pointsKind(entry.kind), fontWeight = FontWeight.SemiBold)
                RecordTime(entry.createdAt)
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "$change R 点",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (positive) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                )
                entry.balanceAfter?.let {
                    Text(
                        "余额 " + it.toPlainString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun RechargeRow(order: RechargeOrder, open: () -> Unit) {
    val paid = order.rechargeStatus == RechargeStatus.PAID
    val colors = MaterialTheme.colorScheme
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = if (paid) colors.tertiaryContainer else colors.secondaryContainer,
                    contentColor = if (paid) colors.onTertiaryContainer else colors.onSecondaryContainer,
                    shape = MaterialTheme.shapes.extraSmall,
                ) {
                    Text(
                        order.rechargeStatus.label,
                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Text(order.amountYuan.toPlainString() + " 元", style = MaterialTheme.typography.titleMedium)
            }
            if (order.number.isNotBlank()) {
                Text("订单 " + order.number, style = MaterialTheme.typography.bodyMedium)
            }
            order.totalPoints?.let {
                Text(it.toPlainString() + " R 点", color = MaterialTheme.colorScheme.primary)
            }
            RecordTime(order.createdAt)
        }
    }
}

private const val RECHARGE_STATUS_INTERVAL_MS = 3_000L
private const val RECHARGE_STATUS_CHECK_LIMIT = 10

@Composable
internal fun RechargeOrderDialog(
    initialOrder: RechargeOrder,
    lookupOrder: (suspend (String) -> RechargeOrder?)?,
    onOrderUpdated: (RechargeOrder) -> Unit,
    onPaid: () -> Unit,
    onSessionExpired: () -> Unit,
    onDismiss: () -> Unit,
    checkout: RechargeCheckout? = null,
    openCheckout: (String) -> Boolean = { false },
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lookupLatest by rememberUpdatedState(lookupOrder)
    val updateHistory by rememberUpdatedState(onOrderUpdated)
    val refreshWallet by rememberUpdatedState(onPaid)
    val expireSession by rememberUpdatedState(onSessionExpired)
    val closeDialog by rememberUpdatedState(onDismiss)
    var order by remember(initialOrder.number) { mutableStateOf(initialOrder) }
    var checkRound by remember(initialOrder.number) { mutableIntStateOf(0) }
    var attempts by remember(checkRound) { mutableIntStateOf(0) }
    var inFlight by remember(checkRound) { mutableStateOf(false) }
    var problem by remember(checkRound) { mutableStateOf<String?>(null) }
    var opened by remember(initialOrder.number) { mutableStateOf(false) }
    var launchFailed by remember(initialOrder.number) { mutableStateOf(false) }
    var verified by remember(initialOrder.number) { mutableStateOf(false) }
    val canLookup = lookupOrder != null && initialOrder.number.isNotBlank()
    val manual = checkRound > 0

    fun canCheckAgain() = problem == null && attempts < RECHARGE_STATUS_CHECK_LIMIT &&
        (order.rechargeStatus == RechargeStatus.PENDING || manual && attempts == 0)

    LaunchedEffect(lifecycle, initialOrder.number, canLookup, checkRound) {
        if (!canLookup) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Returning from the cashier never proves payment. Start a fresh server check.
            if (checkout != null && !order.rechargeStatus.terminal) {
                attempts = 0
                problem = null
                verified = false
            }
            while (canCheckAgain()) {
                if ((!manual && checkout == null) || attempts > 0) delay(RECHARGE_STATUS_INTERVAL_MS)
                val lookup = lookupLatest ?: break
                inFlight = true
                attempts++
                try {
                    val latest = lookup(initialOrder.number)
                    currentCoroutineContext().ensureActive()
                    if (latest != null && latest.number == initialOrder.number) {
                        if (checkout != null && (latest.amountYuan.compareTo(initialOrder.amountYuan) != 0 ||
                                latest.totalPoints?.compareTo(checkNotNull(initialOrder.totalPoints)) != 0)
                        ) {
                            problem = "订单金额或点数已变更，请关闭后查看充值记录。"
                            break
                        }
                        verified = true
                        val justPaid = latest.rechargeStatus == RechargeStatus.PAID &&
                            order.rechargeStatus != RechargeStatus.PAID
                        order = latest
                        updateHistory(latest)
                        if (justPaid) refreshWallet()
                    } else {
                        problem = "最新充值记录中未找到此订单。"
                    }
                } catch (error: StudyApiException) {
                    currentCoroutineContext().ensureActive()
                    if (error.problem == ApiProblem.SESSION_EXPIRED) {
                        closeDialog()
                        expireSession()
                        break
                    }
                    problem = error.problem.message
                } finally {
                    inFlight = false
                }
            }
        }
    }

    val checking = canLookup && (inFlight || canCheckAgain())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(when {
                checkout == null -> "充值订单详情"
                order.rechargeStatus == RechargeStatus.PAID -> "充值成功"
                opened -> "确认到账"
                else -> "确认充值"
            })
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(if (order.number.isBlank()) "订单号未提供" else "订单号 ${order.number}")
                val status = if (problem == null) "订单状态" else "上次状态"
                Text(
                    "$status ${order.rechargeStatus.label}",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (order.rechargeStatus == RechargeStatus.PAID) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.primary,
                )
                Text("金额 ${order.amountYuan.toPlainString()} 元")
                order.totalPoints?.let { Text("${it.toPlainString()} R 点") }
                if (order.createdAt.isNotBlank()) RecordTime(order.createdAt, "创建时间")
                else if (checkout == null) Text("创建时间未提供")
                if (checkout != null && order.rechargeStatus == RechargeStatus.PENDING) {
                    val link = checkout.paymentUrl
                    if (link == null) {
                        Text("在线收银台暂不可用，请凭订单号联系客服。")
                    } else {
                        Text("支付方式  ${checkout.method.label}")
                        Text(
                            if (opened) "如果已付款，请等待到账确认，勿重复付款。"
                            else "请核对收银台金额，金额不符时请勿付款。付款后请返回知学查看到账结果。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (launchFailed) Text("无法打开收银台，请检查浏览器后重试。", color = MaterialTheme.colorScheme.error)
                        if (!opened || !checking) {
                            Button(
                                onClick = {
                                    launchFailed = !openCheckout(link)
                                    if (!launchFailed) opened = true
                                },
                                enabled = verified && problem == null && !inFlight,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(if (opened) "继续支付" else "前往支付 ¥${order.amountYuan.toPlainString()}")
                            }
                        }
                    }
                }
                val detail = when {
                    problem != null -> problem
                    checking -> "正在查询订单状态"
                    canLookup && order.rechargeStatus == RechargeStatus.PENDING -> "仍未收到到账确认。"
                    else -> null
                }
                detail?.let {
                    Text(
                        text = it,
                        color = if (problem == null) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        dismissButton = {
            if (canLookup && !checking && !order.rechargeStatus.terminal) {
                TextButton(onClick = { checkRound++ }) {
                    Text(if (problem != null || order.rechargeStatus == RechargeStatus.PENDING) "重试" else "刷新状态")
                }
            }
        },
    )
}

private fun pointsKind(kind: String): String = when (kind.lowercase()) {
    "recharge" -> "充值"
    "adjust" -> "人工调整"
    "consume_point" -> "课程服务扣点"
    "consume" -> "消费"
    "grant" -> "注册赠送"
    "launch_grant" -> "上线回馈"
    else -> "账变"
}

private enum class RechargeStatus(val label: String, val terminal: Boolean = false) {
    PENDING("待支付"),
    PAID("已到账", terminal = true),
    CANCELLED("已取消", terminal = true),
    EXPIRED("已过期", terminal = true),
    UNKNOWN("状态待更新"),
}

private val RechargeOrder.rechargeStatus: RechargeStatus
    get() = RechargeStatus.entries.firstOrNull { it.name.equals(status.trim(), ignoreCase = true) }
        ?: RechargeStatus.UNKNOWN
