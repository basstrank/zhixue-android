package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.LearningAccount

private val platformAccounts = LearningAccount.entries.groupBy { it.platform }

@Composable
fun AccountStatusScreen(
    checks: Map<LearningAccount, LoadState<Unit>>,
    refreshAll: () -> Unit,
    refresh: (LearningAccount) -> Unit,
    login: (LearningAccount) -> Unit,
) {
    val verified = checks.values.count { it is LoadState.Ready }
    val checking = checks.values.any { it == LoadState.Loading }
    ScrollPage {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "已授权 $verified / ${LearningAccount.entries.size} 项服务",
                Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            )
            TextButton(onClick = refreshAll, enabled = !checking) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("全部刷新", Modifier.padding(start = 4.dp))
            }
        }
        platformAccounts.forEach { (platform, accounts) ->
            Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    SectionTitle(platform.label)
                    accounts.forEachIndexed { index, account ->
                        if (index > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        AccountStatusRow(
                            account, checks[account] ?: LoadState.Idle,
                            refresh = { refresh(account) }, login = { login(account) },
                        )
                    }
                }
            }
        }
        Text(
            "学习通课程和签到分别授权。智慧职教课程和签到共用一个登录状态。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AccountStatusRow(
    account: LearningAccount,
    state: LoadState<Unit>,
    refresh: () -> Unit,
    login: () -> Unit,
) {
    val service = when (account) {
        LearningAccount.CHAOXING_COURSES, LearningAccount.ZHIHUISHU -> "课程"
        LearningAccount.CHAOXING_ATTENDANCE -> "签到"
        LearningAccount.ICVE -> "课程与签到"
    }
    val name = account.platform.label + service
    val colors = MaterialTheme.colorScheme
    val failure = state as? LoadState.Failed
    val needsLogin = failure?.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED
    val checking = state == LoadState.Loading
    val label = when {
        checking -> "检查中…"
        state is LoadState.Ready -> "已授权"
        needsLogin -> "需要登录"
        state == LoadState.Idle -> "待检查"
        else -> "暂无法确认"
    }
    val tint = when {
        state is LoadState.Ready -> colors.tertiary
        needsLogin -> colors.error
        else -> colors.onSurfaceVariant
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (checking) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            val icon = when {
                state is LoadState.Ready -> Icons.Outlined.CheckCircle
                needsLogin -> Icons.Outlined.Lock
                else -> Icons.Outlined.Warning
            }
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(service, style = MaterialTheme.typography.bodyLarge)
            Text(label, color = tint, style = MaterialTheme.typography.labelMedium)
        }
        if (needsLogin) {
            FilledTonalButton(
                onClick = login, modifier = Modifier.semantics { contentDescription = "重新登录$name" },
            ) { Text("重新登录") }
        }
        if (!checking) {
            IconButton(onClick = refresh) {
                Icon(Icons.Outlined.Refresh, contentDescription = "刷新$name")
            }
        }
    }
    if (failure != null && !needsLogin) {
        Text(failure.message, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}
