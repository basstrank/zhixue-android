package asia.iceleo.study.ui.update

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.integerResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import asia.iceleo.study.BuildConfig
import asia.iceleo.study.R

@Composable
internal fun InstalledUpdateAnnouncement() {
    val version = integerResource(R.integer.update_announcement_version)
    if (version != BuildConfig.VERSION_CODE) return

    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences("update_announcements", Context.MODE_PRIVATE)
    }
    val readKey = "read_$version"
    var read by remember(preferences, readKey) {
        mutableStateOf(preferences.getBoolean(readKey, false))
    }
    if (read) return

    val dismiss = {
        preferences.edit { putBoolean(readKey, true) }
        read = true
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.update_announcement_title)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.update_announcement_version_label, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.titleSmall,
                )
                for (note in stringArrayResource(R.array.update_announcement_notes)) {
                    Text(note)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = dismiss) { Text(stringResource(R.string.update_announcement_confirm)) }
        },
    )
}
