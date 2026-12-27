package asia.iceleo.study.ui

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.WeeklyReport
import asia.iceleo.study.data.courseZone
import asia.iceleo.study.data.weekStart
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private val shortDate = DateTimeFormatter.ofPattern("M月d日")
private val longDate = DateTimeFormatter.ofPattern("yyyy年M月d日")
private val earliestMonday = LocalDate.of(2000, 1, 3)

@Composable
fun WeeklyReportScreen(
    sessionKey: String,
    load: suspend (LocalDate) -> WeeklyReport,
    onExpired: () -> Unit,
    openWallet: () -> Unit,
) {
    var today by remember { mutableStateOf(LocalDate.now(courseZone)) }
    var selected by rememberSaveable(sessionKey) { mutableStateOf<Long?>(null) }
    val current = today.weekStart()
    val start = selected?.let { LocalDate.ofEpochDay(it).coerceAtMost(current) } ?: current
    val end = start.plusDays(6)
    var picking by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val select: (LocalDate) -> Unit = { day ->
        selected = day.weekStart().coerceAtLeast(earliestMonday).takeIf { it < current }?.toEpochDay()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        today = LocalDate.now(courseZone)
        refresh++
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            today = LocalDate.now(courseZone)
        }
    }
    if (picking) {
        val context = LocalContext.current
        DisposableEffect(context, start, today) {
            val dialog = DatePickerDialog(context, { _, y, m, d -> select(LocalDate.of(y, m + 1, d)) },
                start.year, start.monthValue - 1, start.dayOfMonth)
            val zone = ZoneId.systemDefault()
            dialog.datePicker.minDate = earliestMonday.atStartOfDay(zone).toInstant().toEpochMilli()
            dialog.datePicker.maxDate = today.atStartOfDay(zone).toInstant().toEpochMilli()
            dialog.setOnDismissListener { picking = false }
            dialog.show()
            onDispose { dialog.setOnDismissListener(null); dialog.dismiss() }
        }
    }
    // Give each week its own state so a cancelled request cannot overwrite a new selection.
    var result by remember(sessionKey, start, refresh) { mutableStateOf<LoadState<WeeklyReport>>(LoadState.Loading) }
    LaunchedEffect(sessionKey, start, refresh) {
        if (refresh == 0) return@LaunchedEffect
        result = try {
            LoadState.Ready(load(start))
        } catch (error: StudyApiException) {
            ensureActive()
            if (error.problem == ApiProblem.SESSION_EXPIRED) onExpired()
            LoadState.Failed(error.problem.message)
        }
    }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        key(start) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Surface(shape = MaterialTheme.shapes.large, color = colors.primaryContainer) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (start == current) "本周 · 北京时间" else "往期 · 北京时间",
                                    Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.labelLarge)
                                if (start != current) TextButton(onClick = { select(current) }) { Text("回到本周") }
                                IconButton(onClick = { refresh++ }, enabled = result != LoadState.Loading) {
                                    Icon(Icons.Outlined.Refresh, "刷新周报")
                                }
                            }
                            Text("${start.format(longDate)} 至 ${end.format(if (end.year == start.year) shortDate else longDate)}",
                                Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.titleMedium)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { select(start.minusWeeks(1)) }, enabled = start > earliestMonday) { Text("上一周") }
                                TextButton(onClick = { picking = true }) { Text("选择日期") }
                                TextButton(onClick = { select(start.plusWeeks(1)) }, enabled = start < current) { Text("下一周") }
                            }
                        }
                    }
                }
                when (val state = result) {
                    is LoadState.Failed -> item {
                        Text(state.message, color = colors.error)
                        TextButton(onClick = { refresh++ }) { Text("重试") }
                    }
                    is LoadState.Ready -> {
                        val report = state.value
                        item { WeekOverview(report) }
                        item { Spending(report, today, openWallet) }
                        item {
                            Text("课程进度", style = MaterialTheme.typography.titleMedium)
                            Text("按平台和课程编号去重，缺少编号时按课程名合并。完成以课程任务记录为准，已知的部分章节任务不计整课。",
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            if (report.unidentified > 0) Text("有 ${report.unidentified} 条任务无法区分课程，未计入课程数。",
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                        if (report.courses.isEmpty()) item {
                            Text("本周暂无可统计的课程记录", color = colors.onSurfaceVariant)
                        }
                        items(report.courses) { row ->
                            Surface(shape = MaterialTheme.shapes.medium) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(row.name, style = MaterialTheme.typography.titleSmall)
                                    Text("${row.platform.label} · ${row.day.format(shortDate)} · ${row.progress}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (row.completed) colors.tertiary else colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    else -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                }
            }
        }
    }
}

@Composable
private fun WeekOverview(report: WeeklyReport) {
    Surface(shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("学习课程" to "${report.courses.size} 门", "已完成" to "${report.completed} 门",
                    "R 点消费" to report.spent.toPlainString()).forEach { (label, value) ->
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (report.courses.isNotEmpty()) LinearProgressIndicator(
                progress = { report.completed.toFloat() / report.courses.size },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun Spending(report: WeeklyReport, today: LocalDate, openWallet: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("钱包扣款 · ${report.debits} 笔", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = openWallet) { Text("查看钱包") }
            }
            val peak = report.days.maxOf { it.amount }.toDouble()
            if (report.debits == 0L) Text("本周暂无扣款", color = colors.onSurfaceVariant)
            else report.days.filter { it.date <= today }.forEach { day ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(day.date.format(shortDate), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { (day.amount.toDouble() / peak).toFloat() },
                        modifier = Modifier.weight(1f))
                    Text("${day.count} 笔 · ${day.amount.toPlainString()} R 点", style = MaterialTheme.typography.labelLarge)
                }
            }
            Text("汇总当周所有负数账变，充值和退款不抵扣消费。", Modifier.padding(top = 8.dp),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}
