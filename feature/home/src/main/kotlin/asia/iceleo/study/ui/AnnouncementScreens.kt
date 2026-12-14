package asia.iceleo.study.ui

import android.text.Html
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.Announcement
import asia.iceleo.study.data.readerKey

@Composable
fun AnnouncementsScreen(
    state: LoadState<List<Announcement>>,
    retry: () -> Unit,
    openOriginal: (Announcement) -> Unit,
) {
    when (state) {
        LoadState.Idle, LoadState.Loading -> Box(
            Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            LoadingMessage("正在读取公告")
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
fun AnnouncementReader(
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
