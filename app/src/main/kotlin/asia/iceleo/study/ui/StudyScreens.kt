package asia.iceleo.study.ui

import android.text.Html
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.readerKey

private data class ServiceLink(val title: String, val page: StudyPage)

private val learningServices = LearningPage.entries.groupBy(keySelector = { it.platform.label }) {
    ServiceLink(if (it.attendance) "签到记录" else "课程与章节", it.page)
}

private val accountLinks = listOf(
    StudyPage.WALLET, StudyPage.SHOP, StudyPage.SHOP_ORDERS, StudyPage.VAULT, StudyPage.INVITE,
    StudyPage.ACCOUNT, StudyPage.FEEDBACK, StudyPage.PRIVACY,
).map { ServiceLink(it.title, it) }

private enum class TaskFilter(val label: String, private val statuses: Set<DashboardTaskStatus> = emptySet()) {
    ALL("全部"),
    ACTIVE("进行中", setOf(DashboardTaskStatus.RUNNING, DashboardTaskStatus.QUEUED)),
    COMPLETED("已完成", setOf(DashboardTaskStatus.COMPLETED)),
    FAILED("失败", setOf(DashboardTaskStatus.FAILED)),
    ;

    fun matches(task: DashboardTask): Boolean = statuses.isEmpty() || task.status in statuses
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun DashboardScreen(
    balance: LoadState<String>,
    taskStates: Map<DashboardTaskSource, LoadState<List<DashboardTask>>>,
    refresh: () -> Unit,
    refreshTasks: () -> Unit,
    openAnnouncements: () -> Unit,
    openPage: (StudyPage) -> Unit,
    openTask: (DashboardTask) -> Unit,
) {
    val loadedTasks = taskStates.values.flatMap { (it as? LoadState.Ready)?.value.orEmpty() }
        .sortedByDescending(DashboardTask::updatedTime)
    val failedSources = taskStates.filterValues { it is LoadState.Failed }.keys
    val loading = taskStates.isEmpty() || taskStates.values.any { it == LoadState.Loading }
    var filter by rememberSaveable { mutableStateOf(TaskFilter.ALL) }
    var showAllTasks by rememberSaveable { mutableStateOf(false) }
    val matches = loadedTasks.filter(filter::matches)
    val visibleTasks = if (showAllTasks) matches else matches.take(10)
    val byStatus = visibleTasks.groupBy(DashboardTask::status)

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        PullToRefreshBox(
            isRefreshing = taskStates.values.any { it == LoadState.Loading },
            onRefresh = {
                refresh()
                refreshTasks()
            },
            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item { PageTitle("工作台") }
                item { BalanceCard(balance, refresh, "查看钱包") { openPage(StudyPage.WALLET) } }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SectionTitle("任务")
                        TextButton(onClick = refreshTasks, enabled = !loading) { Text("刷新任务") }
                    }
                }
                if (loading) item { Text("正在读取任务") }
                if (failedSources.isNotEmpty()) {
                    item { Text(failedSources.joinToString("、") { it.title } + "的任务暂时无法读取。") }
                }
                if (!loading && failedSources.isEmpty() && loadedTasks.isEmpty()) {
                    item { Text("暂无任务") }
                }
                if (loadedTasks.isNotEmpty()) {
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TaskFilter.entries.forEach { option ->
                                FilterChip(
                                    selected = filter == option,
                                    onClick = {
                                        filter = option
                                        showAllTasks = false
                                    },
                                    label = { Text("${option.label} ${loadedTasks.count(option::matches)}") },
                                )
                            }
                        }
                    }
                    if (matches.isEmpty()) item { Text("暂无符合条件的任务") }
                }
                DashboardTaskStatus.entries.forEach { status ->
                    val group = byStatus[status].orEmpty()
                    if (group.isNotEmpty()) {
                        item { Text(status.label, style = MaterialTheme.typography.titleSmall) }
                        items(group) { task -> DashboardTaskCard(task) { openTask(task) } }
                    }
                }
                if (matches.size > 10) {
                    item {
                        TextButton(onClick = { showAllTasks = !showAllTasks }) {
                            Text(if (showAllTasks) "收起任务" else "查看全部任务")
                        }
                    }
                }
                item { SectionTitle("课程与签到") }
                items(LearningPage.entries) { learning ->
                    EntryRow(learning.page.title) { openPage(learning.page) }
                }
                item { SectionTitle("账户服务") }
                items(listOf(StudyPage.SHOP, StudyPage.VAULT, StudyPage.INVITE)) { page ->
                    EntryRow(page.title) { openPage(page) }
                }
                item { SectionTitle("帮助") }
                item {
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        EntryRow("网站公告", openAnnouncements)
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        EntryRow("使用教程") { openPage(StudyPage.TUTORIAL) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DashboardTaskCard(task: DashboardTask, open: () -> Unit) {
    val modifier = Modifier.fillMaxWidth()
    OutlinedCard(if (task.id == null) modifier else modifier.clickable(onClick = open)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(task.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                val statusColor = if (task.status == DashboardTaskStatus.FAILED) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary
                Text(task.status.label, color = statusColor, style = MaterialTheme.typography.labelLarge)
            }
            Text(
                listOfNotNull(task.source.title, task.progress).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            task.updatedAt?.let { RecordTime(it) }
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
        SectionTitle("帮助")
        EntryRow("网站公告") { openPage(StudyPage.ANNOUNCEMENTS) }
        EntryRow(StudyPage.TUTORIAL.title) { openPage(StudyPage.TUTORIAL) }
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
    openOriginal: (Announcement) -> Unit,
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
            item { TextButton(onClick = retry) { Text("刷新公告") } }
            if (state.value.isEmpty()) {
                item { Text("暂无公告", Modifier.padding(vertical = 12.dp)) }
            }
            items(state.value) { announcement ->
                AnnouncementCard(announcement) { openOriginal(announcement) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnnouncementCard(announcement: Announcement, openOriginal: () -> Unit) {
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
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "收起" else "阅读全文")
                    }
                    TextButton(onClick = openOriginal) { Text("查看公告原文") }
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
internal fun AnnouncementReader(
    state: LoadState<List<Announcement>>,
    titleOrKey: String?,
    date: String,
    retry: () -> Unit,
) {
    ScrollPage {
        when (state) {
            LoadState.Idle, LoadState.Loading -> Text("正在读取公告")
            is LoadState.Failed -> {
                Text(state.message)
                OutlinedButton(onClick = retry) { Text("重试") }
            }
            is LoadState.Ready -> {
                val announcement = remember(state.value, titleOrKey, date) {
                    state.value.firstOrNull { it.publishedAt == date && it.readerKey == titleOrKey }
                        ?: state.value.firstOrNull { it.title == titleOrKey && it.publishedAt == date }
                }
                if (announcement == null) {
                    Text("这条公告已更新，请返回公告列表。")
                    return@ScrollPage
                }
                PageTitle(announcement.title)
                RecordTime(announcement.publishedAt)
                AnnouncementContent(announcement.contentHtml)
            }
        }
    }
}

@Composable
internal fun TutorialScreen(openPage: (StudyPage) -> Unit) {
    ScrollPage {
        SectionTitle("登录和账号")
        Text("使用知学邮箱和密码登录。可以在登录页创建账号或找回密码，在「我的」修改邮箱和密码。")
        OutlinedButton(onClick = { openPage(StudyPage.ACCOUNT) }) { Text("打开账号设置") }

        SectionTitle("学习服务")
        Text("打开学习通、智慧树或智慧职教课程。平台账号未授权时，App 会打开对应的登录页。登录后可查看课程和平台提供的学习进度。")
        Text("可以查看学习通签到历史和智慧职教课堂签到状态。实际签到在对应学习平台完成。")

        SectionTitle("R 点钱包")
        Text("钱包可查看余额、账变和充值记录。持有兑换码时，选择「充值与兑换」提交。")
        OutlinedButton(onClick = { openPage(StudyPage.WALLET) }) { Text("打开 R 点钱包") }

        SectionTitle("反馈")
        Text("遇到问题可在「反馈与建议」描述操作过程，附上截图，并在提交后查看记录。")
        OutlinedButton(onClick = { openPage(StudyPage.FEEDBACK) }) { Text("写反馈") }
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
internal fun ScrollPage(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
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
