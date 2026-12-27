package asia.iceleo.study.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 消息中心：查看历史通知、未读数量、已读与一键全部已读。
 *
 * 系统通知被拒绝时，这里的应用内消息仍然可以查看全部通知。
 */
@Composable
internal fun MessageCenterScreen(
    state: NotificationState,
    messages: List<InboxMessage>,
    reads: InboxReadState,
    onMessage: (InboxMessage) -> Unit,
    checkForUpdate: (() -> Unit)?,
    onMarkAllRead: () -> Unit,
    onRefresh: () -> Unit,
    onRequestPermission: () -> Unit,
    schedules: List<InboxMessage> = emptyList(),
    deadlineWarning: String? = null,
) {
    var filter by rememberSaveable { mutableStateOf(InboxCategory.ALL) }
    val all = filter == InboxCategory.ALL
    val deadlines = filter == InboxCategory.DEADLINE
    val visible = when {
        all -> messages
        deadlines -> schedules
        else -> messages.filter { it.target.category == filter }
    }
    val tasks = all || filter == InboxCategory.TASK
    val feedback = all || filter == InboxCategory.FEEDBACK
    val unread = messages.count(reads::unread)
    val loading = (tasks && state.loading) || (feedback && state.repliesLoading)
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
                            unread > 0 -> "未读 $unread 条"
                            messages.isEmpty() -> "我的消息"
                            else -> "全部已读"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onRefresh, enabled = !state.loading && !state.repliesLoading) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("刷新", Modifier.padding(start = 4.dp))
                        }
                        if (unread > 0) {
                            TextButton(onClick = onMarkAllRead) {
                                Text("全部已读")
                            }
                        }
                    }
                }
            }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    InboxCategory.entries.forEach { category ->
                        FilterChip(selected = category == filter, onClick = { filter = category },
                            label = { Text(category.label) })
                    }
                }
            }
            if (deadlines && deadlineWarning != null) item {
                MessageNotice(deadlineWarning, action = "重试", onAction = onRefresh)
            }
            items(visible, key = { it.key }) { message ->
                MessageCard(
                    title = message.title, body = message.body, unread = reads.unread(message),
                    time = message.time, action = message.target.action, category = message.target.category,
                ) { onMessage(message) }
            }
            if (visible.isEmpty()) {
                when {
                    deadlines -> item { MessageNotice(message = "暂无待截止课程。平台未提供日期时，可在课程详情中设置。") }
                    filter == InboxCategory.UPDATE && checkForUpdate != null ->
                        item { MessageNotice("暂无版本更新提醒", action = "检查更新", onAction = checkForUpdate) }
                    loading -> item { LoadingMessage("正在读取消息") }
                    (!tasks || state.error == null) && (!feedback || state.repliesError == null) ->
                        item { MessageNotice(message = "暂无消息") }
                }
            }
            if ((tasks || deadlines) && (state.needsPermission || !state.systemNotificationsEnabled)) {
                item {
                    MessageNotice(
                        message = "开启系统通知后，可在后台接收课程完成和截止提醒。",
                        action = "开启通知",
                        onAction = onRequestPermission,
                    )
                }
            }
            if (tasks) state.error?.let { message ->
                item { MessageNotice(message = message, error = true, action = "重试", onAction = onRefresh) }
            }
            if (feedback) state.repliesError?.let { message ->
                item { MessageNotice(message = message, error = true, action = "重试", onAction = onRefresh) }
            }
        }
    }
}

@Composable
private fun MessageCard(
    title: String, body: String, unread: Boolean, time: String?, action: String, category: InboxCategory,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val update = category == InboxCategory.UPDATE
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = when {
            update -> colors.primaryContainer
            unread -> colors.secondaryContainer
            else -> colors.surfaceContainerLow
        },
        contentColor = when {
            update -> colors.onPrimaryContainer
            unread -> colors.onSecondaryContainer
            else -> colors.onSurface
        },
        modifier = Modifier
            .fillMaxWidth()
            .semantics { stateDescription = if (unread) "未读" else "已读" }
            .clickable(role = Role.Button, onClickLabel = action, onClick = onClick),
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(when (category) {
                InboxCategory.UPDATE -> Icons.Outlined.Refresh
                InboxCategory.ACCOUNT -> Icons.Outlined.Person
                InboxCategory.FEEDBACK -> Icons.Outlined.Email
                else -> Icons.Outlined.Notifications
            }, contentDescription = null, modifier = Modifier.size(20.dp))
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(body, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                time?.let { RecordTime(it) }
                Text(action, style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
            if (unread) {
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
