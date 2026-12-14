package asia.iceleo.study.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@Composable
fun RechargeScreen(
    state: RechargeState,
    refreshTiers: () -> Unit,
    clearRedemption: () -> Unit,
    redeem: (String) -> Unit,
) {
    var code by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val redeeming = state.redemption == LoadState.Loading
    val canRedeem = state.acceptsCode(code)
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
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.animateContentSize().padding(18.dp),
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
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(if (redeeming) "正在兑换…" else "确认兑换")
                }
                when (val result = state.redemption) {
                    is LoadState.Ready -> Text(
                        "兑换成功，${result.value.toPlainString()} R 点已到账。",
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                    is LoadState.Failed -> Text(result.message, color = MaterialTheme.colorScheme.error)
                    else -> Unit
                }
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionTitle("充值套餐")
            if (state.tiers is LoadState.Ready || state.tiers is LoadState.Failed) {
                TextButton(onClick = refreshTiers) { Text("刷新套餐") }
            }
        }
        Text(
            "知学服务暂未提供 App 在线支付，可使用兑换码充值。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (val tiers = state.tiers) {
            LoadState.Idle, LoadState.Loading -> LoadingMessage("正在读取套餐")
            is LoadState.Failed -> Text(tiers.message, color = MaterialTheme.colorScheme.error)
            is LoadState.Ready -> {
                if (tiers.value.isEmpty()) Text("暂无充值套餐")
                tiers.value.forEach { tier ->
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                        Row(
                            Modifier.fillMaxWidth().padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${tier.totalPoints.toPlainString()} R 点", fontWeight = FontWeight.SemiBold)
                                tier.bonusPoints?.takeIf { it.signum() > 0 }?.let {
                                    Text(
                                        "含赠送 ${it.toPlainString()} R 点",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.tertiary,
                                    )
                                }
                            }
                            Text(
                                "¥${tier.amountYuan.toPlainString()}",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}
