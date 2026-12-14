package asia.iceleo.study.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskStatus

val DashboardTaskStatus.color: Color
    @Composable get() {
        val colors = MaterialTheme.colorScheme
        return when (this) {
            DashboardTaskStatus.COMPLETED -> colors.tertiary
            DashboardTaskStatus.RUNNING, DashboardTaskStatus.QUEUED -> colors.primary
            DashboardTaskStatus.FAILED -> colors.error
            else -> colors.onSurfaceVariant
        }
    }

@Composable
fun TaskStatusBadge(status: DashboardTaskStatus) {
    val color = status.color
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = color.copy(alpha = 0.10f),
        contentColor = color,
    ) {
        Text(
            status.label,
            Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
fun DashboardTaskCard(task: DashboardTask, open: () -> Unit) {
    val shape = MaterialTheme.shapes.medium
    val modifier = Modifier.fillMaxWidth().clip(shape)
    Surface(modifier = if (task.id == null) modifier else modifier.clickable(role = Role.Button, onClick = open)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(task.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TaskStatusBadge(task.status)
            }
            Text(
                listOfNotNull(task.source.title, task.progress).joinToString(" · "),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            task.progressFraction?.let { fraction -> StudyProgressBar(fraction, color = task.status.color) }
            task.updatedAt?.let { RecordTime(it) }
        }
    }
}
