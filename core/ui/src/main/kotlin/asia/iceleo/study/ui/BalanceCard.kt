package asia.iceleo.study.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun BalanceCard(
    balance: LoadState<String>,
    refresh: () -> Unit,
    actionLabel: String,
    action: () -> Unit,
    compact: Boolean = false,
) {
    StudyHero {
        if (compact && balance is LoadState.Ready) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("R 点余额", style = MaterialTheme.typography.labelLarge)
                IconButton(onClick = refresh) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "刷新余额", modifier = Modifier.size(18.dp))
                }
                Text(balance.value, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = action, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                    Text(actionLabel)
                    Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }
            return@StudyHero
        }
        Column(
            Modifier.fillMaxWidth().animateContentSize().padding(start = 20.dp, end = 14.dp, top = 6.dp, bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("R 点余额", style = MaterialTheme.typography.labelLarge)
                IconButton(onClick = refresh, enabled = balance != LoadState.Loading && balance != LoadState.Idle) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "刷新余额", modifier = Modifier.size(18.dp))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (balance) {
                    is LoadState.Ready -> Text(
                        balance.value,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    is LoadState.Failed -> Text(
                        balance.message,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    LoadState.Idle, LoadState.Loading -> Row(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                        Text("正在读取余额", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                TextButton(
                    onClick = action,
                    colors = ButtonDefaults.textButtonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF322C9D),
                    ),
                ) {
                    Text(actionLabel, Modifier.padding(horizontal = 6.dp))
                    Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}
