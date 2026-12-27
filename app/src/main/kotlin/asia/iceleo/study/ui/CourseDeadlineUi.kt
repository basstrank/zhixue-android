package asia.iceleo.study.ui

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import asia.iceleo.study.notify.CourseSchedule
import asia.iceleo.study.notify.DeadlineBook
import java.time.LocalDate

internal fun DeadlineBook.messages(upcomingOnly: Boolean = false): List<InboxMessage> =
    (if (upcomingOnly) upcoming else reminders).map { item ->
        InboxMessage(
            item.event ?: "schedule:${item.id}:${item.date}",
            "${item.platform.label} · ${item.course.title}",
            requireNotNull(item.label),
            InboxTarget.Deadline(item.platform, requireNotNull(item.course.detailKey)),
        )
    }

@Composable
internal fun CourseDeadlineEditor(row: CourseSchedule, change: (LocalDate?, Boolean) -> Unit) {
    val context = LocalContext.current
    val currentChange by rememberUpdatedState(change)
    var picking by rememberSaveable(row.id) { mutableStateOf(false) }
    val manual = row.course.deadline == null
    if (picking && manual && !row.completed) {
        DisposableEffect(context, row.id, row.date) {
            val initial = row.date ?: row.today.plusDays(7)
            val dialog = DatePickerDialog(context, { _, year, month, day ->
                currentChange(LocalDate.of(year, month + 1, day), false)
            }, initial.year, initial.monthValue - 1, initial.dayOfMonth)
            dialog.setOnDismissListener { picking = false }
            dialog.show()
            onDispose { dialog.setOnDismissListener(null); dialog.dismiss() }
        }
    }
    Surface(shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.label ?: if (row.completed) "课程已完成" else "平台未提供截止日期",
                style = MaterialTheme.typography.titleSmall)
            val hint = when {
                row.completed -> "本课程已停止截止提醒。"
                row.date == null -> "可在本机补充日期，提前 7 天、3 天和 1 天提醒。"
                (row.days ?: 0L) <= 0L -> "本课程不再发送截止提醒。"
                else -> (if (manual) "本机设置" else "平台日期") + " · 提前 7 天、3 天和 1 天提醒（北京时间）"
            }
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (manual && !row.completed) {
                Row {
                    TextButton(onClick = { picking = true }) {
                        Text(if (row.date == null) "设置截止日期" else "修改截止日期")
                    }
                    if (row.date != null) TextButton(onClick = { change(null, false) }) { Text("清除日期") }
                }
            }
            if (!row.finished && row.date != null) {
                TextButton(onClick = { change(row.date, !row.marked) }) {
                    Text(if (row.marked) "恢复提醒" else "本机标为已完成")
                }
            }
        }
    }
}
