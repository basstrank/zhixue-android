package asia.iceleo.study.ui

import android.text.Html
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.Announcement
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.StudyPage

private data class ServiceLink(val title: String, val page: StudyPage)

private val learningServices = LearningPage.entries.groupBy(keySelector = { it.platform.label }) {
    ServiceLink(if (it.attendance) "签到记录" else "课程与章节", it.page)
}

private val accountLinks = listOf(
    StudyPage.WALLET, StudyPage.SHOP, StudyPage.VAULT, StudyPage.INVITE,
    StudyPage.ACCOUNT, StudyPage.FEEDBACK,
).map { ServiceLink(it.title, it) }

@Composable
internal fun DashboardScreen(
    balance: LoadState<String>,
    refresh: () -> Unit,
    openAnnouncements: () -> Unit,
    openPage: (StudyPage) -> Unit,
) {
    ScrollPage {
        PageTitle("工作台")
        BalanceCard(balance, refresh, "查看钱包") { openPage(StudyPage.WALLET) }
        SectionTitle("常用入口")
        OutlinedCard(Modifier.fillMaxWidth()) {
            EntryRow("网站公告", openAnnouncements)
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            EntryRow("使用教程") { openPage(StudyPage.TUTORIAL) }
        }
    }
}

@Composable
internal fun BalanceCard(
    balance: LoadState<String>,
    refresh: () -> Unit,
    actionLabel: String,
    action: () -> Unit,
) {
    val heroText = Color(0xFFEEF8F3)
    val heroAccent = Color(0xFFADDCCB)
    val loading = balance == LoadState.Loading || balance == LoadState.Idle
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF123D33), contentColor = heroText),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("R 点余额", style = MaterialTheme.typography.titleMedium, color = heroAccent)
                IconButton(onClick = refresh, enabled = !loading) {
                    Icon(Icons.Filled.Refresh, contentDescription = "刷新余额", tint = heroAccent)
                }
            }
            when (balance) {
                is LoadState.Ready -> Text(
                    balance.value,
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                is LoadState.Failed -> Text(balance.message, style = MaterialTheme.typography.bodyMedium)
                LoadState.Idle, LoadState.Loading -> Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = heroAccent, strokeWidth = 2.dp)
                    Text("正在读取余额")
                }
            }
            TextButton(
                onClick = action,
                colors = ButtonDefaults.textButtonColors(contentColor = heroText),
            ) { Text(actionLabel) }
        }
    }
}

@Composable
internal fun ServicesScreen(openPage: (StudyPage) -> Unit) {
    ScrollPage {
        PageTitle("学习服务")
        learningServices.forEach { (platform, links) ->
            SectionTitle(platform)
            ServiceLinks(links, openPage)
        }
    }
}

@Composable
internal fun AccountScreen(
    email: String,
    openPage: (StudyPage) -> Unit,
    signOut: () -> Unit,
    appearance: StudyAppearance,
    changeAppearance: (StudyAppearance) -> Unit,
) {
    ScrollPage {
        PageTitle("我的")
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("当前知学账号", style = MaterialTheme.typography.labelLarge)
                Text(email, style = MaterialTheme.typography.titleMedium)
            }
        }
        SectionTitle("账户服务")
        ServiceLinks(accountLinks, openPage)
        SectionTitle("外观")
        AppearanceOptions(appearance, changeAppearance)
        OutlinedButton(onClick = signOut, modifier = Modifier.fillMaxWidth()) { Text("退出登录") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceOptions(
    appearance: StudyAppearance,
    changeAppearance: (StudyAppearance) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StudyAppearance.entries.forEach { option ->
            FilterChip(
                selected = option == appearance,
                onClick = { changeAppearance(option) },
                label = { Text(option.label) },
            )
        }
    }
}

@Composable
internal fun AnnouncementsScreen(
    state: LoadState<List<Announcement>>,
    retry: () -> Unit,
    openOriginal: () -> Unit,
) {
    when (state) {
        LoadState.Idle, LoadState.Loading -> Box(
            Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator()
                Text("正在读取公告")
            }
        }
        is LoadState.Failed -> ScrollPage {
            Text(state.message)
            OutlinedButton(onClick = retry) { Text("重试") }
        }
        is LoadState.Ready -> LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.value.isEmpty()) {
                item { Text("暂无公告", Modifier.padding(vertical = 12.dp)) }
            }
            items(state.value) { announcement -> AnnouncementCard(announcement) }
            item {
                TextButton(onClick = openOriginal, modifier = Modifier.padding(bottom = 16.dp)) {
                    Text("查看公告原文")
                }
            }
        }
    }
}

@Composable
private fun AnnouncementCard(announcement: Announcement) {
    var expanded by rememberSaveable(announcement.title) { mutableStateOf(false) }
    val date = announcement.publishedAt.take(10)
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                announcement.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (date.length == 10) {
                Text(date, style = MaterialTheme.typography.bodySmall)
            }
            if (announcement.contentHtml.isNotBlank()) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "收起" else "阅读全文")
                }
                if (expanded) {
                    val content = remember(announcement.contentHtml) {
                        Html.fromHtml(announcement.contentHtml, Html.FROM_HTML_MODE_COMPACT)
                            .toString().trim()
                    }
                    Text(content, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun ServiceLinks(links: List<ServiceLink>, openPage: (StudyPage) -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        links.forEachIndexed { index, link ->
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            EntryRow(link.title) { openPage(link.page) }
        }
    }
}

@Composable
private fun EntryRow(title: String, click: () -> Unit) {
    TextButton(onClick = click, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
        }
    }
}

@Composable
private fun ScrollPage(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

@Composable
private fun PageTitle(title: String) {
    Text(
        title,
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
    )
}
