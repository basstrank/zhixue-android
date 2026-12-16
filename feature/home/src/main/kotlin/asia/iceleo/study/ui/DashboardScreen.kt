package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.StudyPage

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
fun DashboardScreen(
    balance: LoadState<String>,
    taskStates: Map<DashboardTaskSource, LoadState<List<DashboardTask>>>,
    refresh: () -> Unit,
    refreshTasks: () -> Unit,
    openAnnouncements: () -> Unit,
    openPage: (StudyPage) -> Unit,
    openTask: (DashboardTask) -> Unit,
    /** True while a refresh is running even though the current groups stay on screen. */
    refreshing: Boolean = false,
) {
    val loadedTasks = remember(taskStates) {
        taskStates.values.flatMap { (it as? LoadState.Ready)?.value.orEmpty() }
            .sortedByDescending(DashboardTask::updatedTime)
    }
    val failedSources = taskStates.filterValues { it is LoadState.Failed }.keys
    val loading = taskStates.isEmpty() || taskStates.values.any { it == LoadState.Loading }
    var filter by rememberSaveable { mutableStateOf(TaskFilter.ALL) }
    var showAllTasks by rememberSaveable { mutableStateOf(false) }
    val matches = loadedTasks.filter(filter::matches)
    val visibleTasks = if (showAllTasks) matches else matches.take(10)
    val byStatus = visibleTasks.groupBy(DashboardTask::status)

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        PullToRefreshBox(
            isRefreshing = refreshing || taskStates.values.any { it == LoadState.Loading },
            onRefresh = {
                refresh()
                refreshTasks()
            },
            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        PageTitle("工作台")
                        IconButton(onClick = openAnnouncements) {
                            Icon(Icons.Outlined.Notifications, contentDescription = "网站公告")
                        }
                    }
                }
                item { BalanceCard(balance, refresh, "查看钱包") { openPage(StudyPage.WALLET) } }
                item {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        SectionTitle("任务")
                        TextButton(onClick = refreshTasks, enabled = !loading) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("刷新任务", Modifier.padding(start = 4.dp))
                        }
                    }
                    if (loadedTasks.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                }
                if (loading) {
                    if (loadedTasks.isEmpty()) {
                        repeat(3) { item { SkeletonCard() } }
                    } else {
                        item { LoadingMessage("正在刷新任务") }
                    }
                }
                if (failedSources.isNotEmpty()) {
                    item { TaskNotice(failedSources.joinToString("、") { it.title } + "的任务暂时无法读取。", error = true) }
                }
                if (!loading && failedSources.isEmpty() && loadedTasks.isEmpty()) {
                    item { TaskNotice("暂无任务") }
                } else if (loadedTasks.isNotEmpty() && matches.isEmpty()) {
                    item { TaskNotice("暂无符合条件的任务") }
                }
                DashboardTaskStatus.entries.forEach { status ->
                    val group = byStatus[status].orEmpty()
                    if (group.isNotEmpty()) {
                        if (byStatus.size > 1) {
                            item { Text(status.label, style = MaterialTheme.typography.titleSmall) }
                        }
                        itemsIndexed(
                            items = group,
                            key = { index, task ->
                                task.id?.let { "${task.source.name}:$it" } ?: "missing:${status.name}:$index"
                            },
                        ) { _, task ->
                            DashboardTaskCard(task) { openTask(task) }
                        }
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
                item { ServiceLinks(LearningPage.entries.map { it.page }, openPage) }
                item { SectionTitle("账户服务") }
                item { ServiceLinks(listOf(StudyPage.SHOP, StudyPage.VAULT, StudyPage.INVITE), openPage) }
                item { SectionTitle("帮助") }
                item {
                    ServiceLinks(listOf(StudyPage.ANNOUNCEMENTS, StudyPage.TUTORIAL)) { page ->
                        if (page == StudyPage.ANNOUNCEMENTS) openAnnouncements() else openPage(page)
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskNotice(message: String, error: Boolean = false) {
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
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
