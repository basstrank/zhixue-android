package asia.iceleo.study.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.StudyNotification

/**
 * 消息中心：查看历史通知、未读数量、已读与一键全部已读。
 *
 * 系统通知被拒绝时，这里的应用内消息仍然可以查看全部通知。
 */
@Composable
internal fun MessageCenterScreen(
    state: NotificationState,
    onOpen: (StudyNotification) -> Unit,
    onMarkAllRead: () -> Unit,
    onRefresh: () -> Unit,
    onRequestPermission: () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        when {
                            state.unreadCount > 0 -> "未读 ${state.unreadCount} 条"
                            state.items.isEmpty() -> "课程通知"
                            else -> "全部已读"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onRefresh, enabled = !state.loading) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("刷新", Modifier.padding(start = 4.dp))
                        }
                        if (state.unreadCount > 0) {
                            TextButton(onClick = onMarkAllRead, enabled = !state.loading) {
                                Text("全部已读")
                            }
                        }
                    }
                }
            }
            if (state.needsPermission || !state.systemNotificationsEnabled) {
                item {
                    MessageNotice(
                        message = "未开启系统通知，App 在后台或关闭时无法提醒你。应用内消息仍然可以查看。",
                        action = "开启通知",
                        onAction = onRequestPermission,
                    )
                }
            }
            state.error?.let { message ->
                item { MessageNotice(message = message, error = true, action = "重试", onAction = onRefresh) }
            }
            if (state.loading && state.items.isEmpty()) {
                item { LoadingMessage("正在读取消息") }
            }
            if (!state.loading && state.error == null && state.items.isEmpty()) {
                item { MessageNotice(message = "暂无消息") }
            }
            items(state.items, key = { "${it.source?.name}:${it.taskId}" }) { notification ->
                MessageCard(notification) { onOpen(notification) }
            }
        }
    }
}

@Composable
private fun MessageCard(notification: StudyNotification, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (notification.unread) colors.secondaryContainer else colors.surface,
        contentColor = if (notification.unread) colors.onSecondaryContainer else colors.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(Icons.Outlined.Notifications, contentDescription = null, modifier = Modifier.size(20.dp))
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(notification.title, style = MaterialTheme.typography.titleSmall)
                Text(notification.body, style = MaterialTheme.typography.bodyMedium)
                RecordTime(notification.completedAt.ifBlank { notification.createdAt }, "完成于")
            }
            if (notification.unread) {
                Surface(
                    color = colors.primary,
                    shape = CircleShape,
                    modifier = Modifier.padding(top = 6.dp).size(8.dp),
                ) {}
            }
        }
    }
}

@Composable
private fun MessageNotice(
    message: String,
    error: Boolean = false,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (error) colors.errorContainer else colors.surface,
        contentColor = if (error) colors.onErrorContainer else colors.onSurfaceVariant,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                if (error) Icons.Outlined.Warning else Icons.Outlined.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (action != null && onAction != null) {
                TextButton(onClick = onAction) { Text(action) }
            }
        }
    }
}
