package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.PointsEntry
import asia.iceleo.study.data.RechargeOrder
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

@Composable
internal fun WalletScreen(
    balance: LoadState<String>,
    history: WalletHistory,
    refresh: () -> Unit,
    openRecharge: () -> Unit,
) {
    var showOrders by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, top = 10.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { BalanceCard(balance, refresh, "充值与兑换", openRecharge) }
        item {
            TabRow(selectedTabIndex = if (showOrders) 1 else 0) {
                Tab(selected = !showOrders, onClick = { showOrders = false }, text = { Text("账变明细") })
                Tab(selected = showOrders, onClick = { showOrders = true }, text = { Text("充值记录") })
            }
        }
        if (showOrders) {
            historyItems(history.orders, "还没有充值记录", refresh) { RechargeRow(it) }
        } else {
            historyItems(history.ledger, "还没有账变记录", refresh) { PointsRow(it) }
        }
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
            Row(
                Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("正在读取记录")
            }
        }
        is LoadState.Failed -> item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(state.message)
                OutlinedButton(onClick = retry) { Text("重试") }
            }
        }
        is LoadState.Ready -> if (state.value.isEmpty()) {
            item { Text(emptyMessage, Modifier.padding(16.dp)) }
        } else {
            items(state.value) { row(it) }
        }
    }
}

@Composable
private fun PointsRow(entry: PointsEntry) {
    val positive = entry.change.signum() > 0
    val change = (if (positive) "+" else "") + entry.change.toPlainString()
    OutlinedCard(Modifier.fillMaxWidth()) {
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
                    color = if (positive) MaterialTheme.colorScheme.primary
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
private fun RechargeRow(order: RechargeOrder) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(rechargeStatus(order.status), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Text(order.amountYuan.toPlainString() + " 元", fontWeight = FontWeight.SemiBold)
            }
            if (order.number.isNotBlank()) {
                Text("订单 " + order.number, style = MaterialTheme.typography.bodySmall)
            }
            order.totalPoints?.let {
                Text(it.toPlainString() + " R 点", color = MaterialTheme.colorScheme.primary)
            }
            RecordTime(order.createdAt)
        }
    }
}

@Composable
internal fun RecordTime(raw: String) {
    if (raw.isBlank()) return
    val shown = try {
        OffsetDateTime.parse(raw).atZoneSameInstant(ZoneId.systemDefault()).format(RecordTimeFormat)
    } catch (_: DateTimeParseException) {
        raw
    }
    Text(
        shown,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private val RecordTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

private fun pointsKind(kind: String): String = when (kind.lowercase()) {
    "recharge" -> "充值"
    "adjust" -> "人工调整"
    "consume_point" -> "课程服务扣点"
    "consume" -> "消费"
    "grant" -> "注册赠送"
    "launch_grant" -> "上线回馈"
    else -> "账变"
}

private fun rechargeStatus(status: String): String = when (status.lowercase()) {
    "pending" -> "待支付"
    "paid" -> "已到账"
    "cancelled" -> "已取消"
    "expired" -> "已过期"
    else -> "状态待更新"
}
