package com.lsfg.mpvplayer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lsfg.mpvplayer.LsfgApp
import com.lsfg.mpvplayer.data.HistoryEntry
import com.lsfg.mpvplayer.player.PlayerRequest
import com.lsfg.mpvplayer.util.formatTime
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    onPlay: (PlayerRequest) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { (context.applicationContext as LsfgApp).settings }
    var entries by remember { mutableStateOf(store.history()) }
    var query by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("播放历史") },
            actions = {
                if (entries.isNotEmpty()) {
                    TextButton(onClick = { confirmClear = true }) { Text("清空") }
                }
            },
        )

        if (entries.isEmpty()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    Icons.Filled.History,
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Text("还没有播放记录", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "播放过的视频会按时间显示在这里",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                TextButton(onClick = onOpenSettings) { Text("去设置") }
            }
            return@Column
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            singleLine = true,
            placeholder = { Text("搜索标题") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        )

        val filtered = entries.filter {
            query.isBlank() || it.title.contains(query, ignoreCase = true)
        }
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "没有匹配的历史记录",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }

        val grouped = filtered.groupBy { dayLabel(it.updatedAt) }
        LazyColumn(Modifier.fillMaxSize()) {
            listOf("今天", "昨天", "更早").forEach { label ->
                val list = grouped[label] ?: return@forEach
                item(key = "header:$label") {
                    Text(
                        label,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                    )
                }
                items(list, key = { it.url }) { entry ->
                    HistoryRow(
                        entry = entry,
                        onPlay = {
                            val resumePosition = if (
                                entry.duration > 0.0 &&
                                entry.position >= entry.duration - 5.0
                            ) {
                                0.0
                            } else {
                                entry.position
                            }
                            onPlay(
                                PlayerRequest(
                                    title = entry.title,
                                    url = entry.url,
                                    headers = store.headersForSourceKey(entry.sourceKey),
                                    subtitles = emptyList(),
                                    sourceKey = entry.sourceKey,
                                    startPosition = resumePosition,
                                ),
                            )
                        },
                        onDelete = {
                            store.removeHistory(entry.url)
                            entries = store.history()
                        },
                    )
                }
            }
            item { Spacer(Modifier.height(32.dp)) }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空播放历史？") },
            text = { Text("将删除全部历史记录和续播进度，此操作无法撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    store.clearHistory()
                    entries = emptyList()
                    confirmClear = false
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun HistoryRow(
    entry: HistoryEntry,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    val percent = if (entry.duration > 0) {
        (entry.position / entry.duration * 100).toInt().coerceIn(0, 100)
    } else {
        0
    }
    ListItem(
        headlineContent = {
            Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = {
            val date = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                .format(Date(entry.updatedAt))
            val detail = buildString {
                if (entry.duration > 0) {
                    append("${formatTime(entry.position)} / ${formatTime(entry.duration)}")
                    append(" · $percent%")
                } else {
                    append("未记录进度")
                }
                append(" · $date")
            }
            Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        trailingContent = {
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, contentDescription = "删除记录")
            }
        },
        colors = ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay),
    )
    HorizontalDivider(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
    )
}

private fun dayLabel(timestamp: Long): String {
    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    val today = cal.timeInMillis
    val yesterday = today - 24L * 60L * 60L * 1000L
    return when {
        timestamp >= today -> "今天"
        timestamp >= yesterday -> "昨天"
        else -> "更早"
    }
}
