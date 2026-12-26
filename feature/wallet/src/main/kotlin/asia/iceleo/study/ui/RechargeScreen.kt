package asia.iceleo.study.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.PaymentMethod
import asia.iceleo.study.data.RechargeOrder
import asia.iceleo.study.data.RechargeTier
import asia.iceleo.study.data.canPayOnline

@Composable
fun RechargeScreen(
    state: RechargeState,
    refreshTiers: () -> Unit,
    clearRedemption: () -> Unit,
    redeem: (String) -> Unit,
    balance: LoadState<String>? = null,
    refreshBalance: () -> Unit = {},
    openOrders: () -> Unit = {},
    startRecharge: (RechargeTier, PaymentMethod) -> Unit = { _, _ -> },
    closeCheckout: () -> Unit = {},
    lookupOrder: (suspend (String) -> RechargeOrder?)? = null,
    onPaid: () -> Unit = {},
    onSessionExpired: () -> Unit = {},
    openCheckout: (String) -> Boolean = { false },
) {
    var code by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val redeeming = state.redemption == LoadState.Loading
    val canRedeem = state.acceptsCode(code)
    val redeemAction = remember { BringIntoViewRequester() }
    val keyboardHeight = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(canRedeem, keyboardHeight) {
        if (canRedeem) {
            // Focusing the field alone can leave the action below the keyboard.
            withFrameNanos { }
            redeemAction.bringIntoView()
        }
    }
    val submit = {
        if (canRedeem) {
            focus.clearFocus()
            redeem(code.trim())
        }
    }
    LaunchedEffect(state.redemption) {
        if (state.redemption is LoadState.Ready) code = ""
    }

    ScrollPage(Modifier.imePadding()) {
        if (balance != null) BalanceCard(balance, refreshBalance, "充值记录", openOrders)
        RechargeOptions(state, refreshTiers, startRecharge, closeCheckout, openOrders)
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SectionTitle("兑换 R 点")
                OutlinedTextField(
                    value = code,
                    onValueChange = {
                        code = it
                        clearRedemption()
                    },
                    label = { Text("兑换码") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !redeeming,
                    shape = MaterialTheme.shapes.small,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                Button(
                    enabled = canRedeem,
                    onClick = submit,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).bringIntoViewRequester(redeemAction),
                ) {
                    Text(if (redeeming) "正在兑换…" else "确认兑换")
                }
                when (val result = state.redemption) {
                    is LoadState.Ready -> RedemptionResult(
                        "兑换成功，${result.value.toPlainString()} R 点已到账。",
                        failed = false,
                    )
                    is LoadState.Failed -> RedemptionResult(result.message, failed = true)
                    else -> Unit
                }
            }
        }
    }

    (state.checkout as? LoadState.Ready)?.value?.let { checkout ->
        RechargeOrderDialog(
            initialOrder = checkout.order,
            checkout = checkout,
            lookupOrder = lookupOrder,
            openCheckout = openCheckout,
            onOrderUpdated = {},
            onSessionExpired = onSessionExpired,
            onPaid = onPaid,
            onDismiss = closeCheckout,
        )
    }
}

@Composable
private fun RedemptionResult(message: String, failed: Boolean) {
    val receipt = remember { BringIntoViewRequester() }
    Text(
        message,
        modifier = Modifier
            .bringIntoViewRequester(receipt)
            .padding(bottom = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
    )
    LaunchedEffect(message, failed) {
        // Wait for the receipt to be measured before scrolling its parent.
        withFrameNanos { }
        receipt.bringIntoView()
    }
}

@Composable
private fun RechargeOptions(
    state: RechargeState,
    refresh: () -> Unit,
    start: (RechargeTier, PaymentMethod) -> Unit,
    clearError: () -> Unit,
    openOrders: () -> Unit,
) {
    val tiers = (state.tiers as? LoadState.Ready)?.value.orEmpty()
    val methods = (state.methods as? LoadState.Ready)?.value.orEmpty()
    val busy = state.checkout == LoadState.Loading
    var selectedAmount by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedMethod by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = tiers.firstOrNull { it.amountYuan.toPlainString() == selectedAmount && it.canPayOnline }
        ?: tiers.firstOrNull { it.canPayOnline }
    val method = methods.firstOrNull { it.code == selectedMethod } ?: methods.firstOrNull()
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SectionTitle("选择充值套餐") }
        TextButton(onClick = refresh, enabled = !busy) { Text("刷新套餐") }
    }
    when (val result = state.tiers) {
        LoadState.Idle, LoadState.Loading -> LoadingMessage("正在读取套餐")
        is LoadState.Failed -> Text(result.message, color = colors.error)
        is LoadState.Ready -> {
            if (tiers.isEmpty()) Text("暂无充值套餐")
            val columns = if (LocalDensity.current.fontScale > 1.3f) 1 else 2
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                tiers.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { tier ->
                            val active = selected == tier
                            Surface(
                                modifier = Modifier.weight(1f).selectable(
                                    selected = active, enabled = !busy && tier.canPayOnline, role = Role.RadioButton,
                                    onClick = { selectedAmount = tier.amountYuan.toPlainString() },
                                ),
                                shape = MaterialTheme.shapes.medium,
                                color = if (active) colors.primaryContainer else colors.surface,
                                contentColor = if (active) colors.onPrimaryContainer else colors.onSurface,
                                border = BorderStroke(if (active) 2.dp else 1.dp, if (active) colors.primary else colors.outlineVariant),
                            ) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "¥${tier.amountYuan.toPlainString()}", modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                                        )
                                        if (active) Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = colors.primary)
                                    }
                                    Text("${tier.totalPoints.toPlainString()} R 点", fontWeight = FontWeight.Medium)
                                    val gift = tier.bonusPoints?.takeIf { it.signum() > 0 }
                                    Text(
                                        when {
                                            !tier.canPayOnline -> "暂不支持在线支付"
                                            gift != null -> "含赠送 ${gift.toPlainString()} R 点"
                                            else -> "基础套餐"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (gift != null) colors.tertiary else colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (row.size < columns) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
    if (tiers.isNotEmpty()) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle("支付方式")
                when (val available = state.methods) {
                    LoadState.Idle, LoadState.Loading -> LoadingMessage("正在读取支付方式")
                    is LoadState.Failed -> Text(available.message, color = colors.error)
                    is LoadState.Ready -> {
                        if (methods.isEmpty()) Text("在线支付暂未开放，仍可使用兑换码。")
                        methods.forEach { option ->
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                                    selected = option == method, enabled = !busy, role = Role.RadioButton,
                                    onClick = { selectedMethod = option.code },
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(option.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                RadioButton(selected = option == method, onClick = null, enabled = !busy)
                            }
                        }
                    }
                }
                if (selected != null && method != null) {
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("预计到账", Modifier.weight(1f), color = colors.onSurfaceVariant)
                        Text(
                            "${selected.totalPoints.toPlainString()} R 点" +
                                if (selected.bonusPoints?.signum() == 1) "（含赠送）" else "",
                            fontWeight = FontWeight.SemiBold, color = colors.primary,
                        )
                    }
                    Button(
                        onClick = { start(selected, method) },
                        enabled = state.canCreate(selected, method),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    ) {
                        Text(if (busy) "正在创建订单…" else "确认下单  ¥${selected.amountYuan.toPlainString()}")
                    }
                    Text(
                        "充值不退，请按需选择。下单后可核对金额，再前往收银台付款。",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
    if (state.checkout is LoadState.Failed) {
        Surface(shape = MaterialTheme.shapes.medium, color = colors.errorContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text(state.checkout.message)
                Row {
                    TextButton(onClick = { clearError(); openOrders() }) { Text("查看充值记录") }
                    TextButton(onClick = { clearError(); refresh() }) { Text("重新选择") }
                }
            }
        }
    }
}
