package asia.iceleo.study.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.CourseTaskChapter
import asia.iceleo.study.data.CourseTaskRange

private enum class Boundary(val label: String, val defaultText: String) {
    START("从哪里开始", "从头开始"),
    END("到哪里结束", "学到最后"),
}

@Composable
internal fun CourseRangePicker(
    chapters: List<CourseTaskChapter>,
    range: CourseTaskRange,
    valid: Boolean,
    enabled: Boolean,
    onChange: (CourseTaskRange) -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf<Boundary?>(null) }
    val start = range.startChapterId?.let { id -> chapters.indexOfFirst { it.id == id } } ?: 0
    val end = range.endChapterId?.let { id -> chapters.indexOfFirst { it.id == id } } ?: chapters.lastIndex
    val summary = when {
        range.isFullCourse -> "全部"
        start < 0 || end < 0 -> "内容已更新，请重新选择范围"
        !valid -> "结束位置不能早于开始位置"
        else -> "共 ${end - start + 1} 项，含起止项"
    }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("学习范围", style = MaterialTheme.typography.bodyMedium)
            Text(
                summary,
                Modifier.weight(1f).padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (valid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
            if (!range.isFullCourse) {
                TextButton(onClick = { onChange(CourseTaskRange()) }, enabled = enabled) { Text("重置") }
            }
        }
        Surface(
            Modifier.padding(top = 6.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column {
                Boundary.entries.forEach { boundary ->
                    val isStart = boundary == Boundary.START
                    val id = if (isStart) range.startChapterId else range.endChapterId
                    val index = if (isStart) start else end
                    val label = when {
                        id == null -> boundary.defaultText
                        index < 0 -> "请重新选择"
                        else -> "${index + 1} · ${chapters[index].title}"
                    }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(enabled = enabled, role = Role.Button) { editing = boundary }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(boundary.label, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            label, Modifier.weight(1f).padding(horizontal = 10.dp),
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null)
                    }
                    if (enabled && editing == boundary) {
                        ChapterDialog(boundary, chapters, id, onDismiss = { editing = null }) { selected ->
                            editing = null
                            onChange(if (isStart) range.copy(startChapterId = selected) else range.copy(endChapterId = selected))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChapterDialog(
    boundary: Boundary,
    chapters: List<CourseTaskChapter>,
    selectedId: String?,
    onDismiss: () -> Unit,
    onSelect: (String?) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val options = remember(chapters, query) {
        val term = query.trim()
        chapters.withIndex().filter { (index, chapter) ->
            chapter.title.contains(term, ignoreCase = true) || (index + 1).toString() == term
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(boundary.label) },
        text = {
            Column {
                if (chapters.size >= SEARCH_THRESHOLD) {
                    LearningSearch("搜索名称或序号", query) { query = it }
                }
                key(query) {
                    val selected = chapters.indexOfFirst { it.id == selectedId }
                    val list = rememberLazyListState(if (query.isBlank()) selected.coerceAtLeast(0) else 0)
                    LazyColumn(Modifier.heightIn(max = 360.dp).selectableGroup(), state = list) {
                        if (query.isBlank()) {
                            item { ChapterChoice(boundary.defaultText, selectedId == null) { onSelect(null) } }
                        } else if (options.isEmpty()) {
                            item { Text("未找到匹配的内容", Modifier.padding(vertical = 16.dp)) }
                        }
                        items(options, key = { it.value.id }) { (index, chapter) ->
                            ChapterChoice("${index + 1} · ${chapter.title}", chapter.id == selectedId) {
                                onSelect(chapter.id)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ChapterChoice(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(title, Modifier.padding(start = 12.dp))
    }
}
