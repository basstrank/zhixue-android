package asia.iceleo.study.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import asia.iceleo.study.data.serverInstant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun RecordTime(raw: String, label: String? = null) {
    if (raw.isBlank()) return
    val shown = serverInstant(raw)?.atZone(ZoneId.systemDefault())?.format(RecordTimeFormat) ?: raw
    Text(
        if (label == null) shown else "$label $shown",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private val RecordTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
