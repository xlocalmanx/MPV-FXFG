package com.lsfg.mpvplayer.ui

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lsfg.mpvplayer.LsfgApp
import com.lsfg.mpvplayer.data.MediaEntry
import com.lsfg.mpvplayer.player.PlayerRequest
import com.lsfg.mpvplayer.util.fileExt
import com.lsfg.mpvplayer.util.findSubtitlesFor
import com.lsfg.mpvplayer.util.formatSize
import com.lsfg.mpvplayer.util.formatTime
import com.lsfg.mpvplayer.util.isAudioFile
import com.lsfg.mpvplayer.util.isPlayableMedia
import com.lsfg.mpvplayer.util.isVideoFile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onPlay: (PlayerRequest) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val vm: LibraryViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var showUrlDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    val store = remember { (context.applicationContext as LsfgApp).settings }
    var history by remember { mutableStateOf(store.history()) }

    LaunchedEffect(Unit) {
        val keys = store.connections().map { "w:${it.id}" } +
            store.localRoots().map { "l:${it.id}" }
        if (keys != state.sources.map { it.key }) {
            vm.loadSources()
        }
    }
    LaunchedEffect(state.currentUrl) {
        history = store.history()
    }

    LaunchedEffect(state.currentUrl) {
        if (state.scrollIndex > 0) listState.scrollToItem(state.scrollIndex)
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { vm.onScroll(it) }
    }

    BackHandler {
        if (!vm.goBack()) (context as? Activity)?.finish()
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("媒体库") },
            actions = {
                IconButton(onClick = { showUrlDialog = true }) {
                    Icon(Icons.Filled.Link, contentDescription = "播放网络链接")
                }
                Box {
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(
                            if (state.sortMode == "name") Icons.Filled.SortByAlpha
                            else Icons.Filled.ArrowUpward,
                            contentDescription = "排序",
                        )
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                    ) {
                        listOf(
                            "name" to "按名称",
                            "time" to "按修改时间",
                            "size" to "按大小",
                        ).forEach { (mode, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    vm.setSortMode(mode)
                                    showSortMenu = false
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(if (state.sortAsc) "切换为降序" else "切换为升序") },
                            onClick = {
                                vm.toggleSort()
                                showSortMenu = false
                            },
                        )
                    }
                }
                IconButton(onClick = { vm.refresh() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                }
            },
        )

        if (state.sources.isEmpty()) {
            EmptySources(onOpenSettings) { showUrlDialog = true }
            return@Column
        }

        SourceSelector(state) { vm.selectSource(it) }

        OutlinedTextField(
            value = state.query,
            onValueChange = { vm.setQuery(it) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            singleLine = true,
            placeholder = { Text("在当前目录搜索") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {}),
        )

        if (state.crumbTitles.isNotEmpty()) {
            Text(
                text = state.crumbTitles.joinToString(" / "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        val resumable = history
            .filter { it.position > 5.0 && (it.duration <= 0.0 || it.position < it.duration - 5.0) }
            .take(3)
        if (
            resumable.isNotEmpty() &&
            state.crumbTitles.size <= 1 &&
            state.query.isBlank()
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Text(
                    "继续观看",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                )
                resumable.forEach { h ->
                    ListItem(
                        headlineContent = {
                            Text(h.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = {
                            val detail = if (h.duration > 0) {
                                "${formatTime(h.position)} / ${formatTime(h.duration)}"
                            } else {
                                "继续播放"
                            }
                            Text(detail)
                        },
                        leadingContent = {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        },
                        colors = ListItemDefaults.colors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onPlay(
                                    PlayerRequest(
                                        title = h.title,
                                        url = h.url,
                                        headers = store.headersForSourceKey(h.sourceKey),
                                        subtitles = emptyList(),
                                        sourceKey = h.sourceKey,
                                        startPosition = h.position,
                                    ),
                                )
                            },
                    )
                }
            }
        }

        if (state.error != null && state.entries.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    state.error.orEmpty(),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.refresh() }) { Text("重试") }
            }
        }

        Box(Modifier.fillMaxSize()) {
            when {
                state.loading && state.entries.isEmpty() -> Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
                state.error != null && state.entries.isEmpty() ->
                    ErrorState(state.error!!) { vm.refresh() }
                state.entries.isEmpty() -> Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (state.query.isNotBlank()) "没有匹配项" else "此目录为空",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    items(state.entries, key = { it.url }) { entry ->
                        MediaRow(entry) {
                            if (entry.isDirectory) {
                                vm.openDirectory(entry)
                            } else if (isPlayableMedia(entry.name)) {
                                onPlay(
                                    PlayerRequest(
                                        title = entry.name,
                                        url = entry.url,
                                        headers = vm.headersForCurrent(),
                                        subtitles = findSubtitlesFor(entry, state.rawEntries),
                                        sourceKey = state.selectedKey ?: "",
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUrlDialog) {
        UrlPlayDialog(
            onDismiss = { showUrlDialog = false },
            onPlay = { url ->
                showUrlDialog = false
                onPlay(
                    PlayerRequest(
                        title = titleFromUrl(url),
                        url = url,
                        headers = emptyMap(),
                        subtitles = emptyList(),
                    ),
                )
            },
        )
    }
}

private fun titleFromUrl(url: String): String {
    val trimmed = url.trim()
    val parsed = runCatching { Uri.parse(trimmed) }.getOrNull()
    val last = parsed?.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
    return last.takeIf { it.isNotBlank() && it != "/" }
        ?: parsed?.host?.takeIf { it.isNotBlank() }
        ?: "网络视频"
}

@Composable
private fun UrlPlayDialog(onDismiss: () -> Unit, onPlay: (String) -> Unit) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("播放网络链接") },
        text = {
            Column {
                Text(
                    "粘贴网页视频直链（mp4/m3u8/webm 等），或 WebDAV 文件链接。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("视频链接") },
                    placeholder = { Text("https://example.com/video.mp4") },
                    minLines = 2,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onPlay(url.trim()) },
                enabled = url.trim().isNotBlank(),
            ) { Text("播放") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun SourceSelector(state: LibraryUiState, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val current = state.sources.firstOrNull { it.key == state.selectedKey }
    Box(Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
        TextButton(onClick = { expanded = true }) {
            Text(current?.name ?: "选择媒体源")
            Text(" ▽", style = MaterialTheme.typography.labelSmall)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            state.sources.forEach { s ->
                DropdownMenuItem(
                    leadingIcon = {
                        Icon(
                            if (s.kind == SOURCE_LOCAL) Icons.Filled.Folder else Icons.Filled.Cloud,
                            contentDescription = null,
                        )
                    },
                    text = { Text(s.name) },
                    onClick = {
                        expanded = false
                        onSelect(s.key)
                    },
                )
            }
        }
    }
}

@Composable
private fun MediaRow(entry: MediaEntry, onClick: () -> Unit) {
    ListItem(
        headlineContent = {
            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = {
            val sub = if (entry.isDirectory) "文件夹" else {
                listOfNotNull(
                    fileExt(entry.name).uppercase().ifBlank { null },
                    formatSize(entry.size).ifBlank { null },
                ).joinToString(" · ")
            }
            if (sub.isNotBlank()) Text(sub)
        },
        leadingContent = {
            Icon(
                if (entry.isDirectory) Icons.Filled.Folder else {
                    when {
                        isVideoFile(entry.name) -> Icons.Outlined.Movie
                        isAudioFile(entry.name) -> Icons.Filled.MusicNote
                        else -> Icons.Filled.InsertDriveFile
                    }
                },
                contentDescription = null,
                tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
}

@Composable
private fun EmptySources(onOpenSettings: () -> Unit, onPlayUrl: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Filled.CloudOff,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Text("还没有媒体源", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "到设置页添加 WebDAV 服务器或本地文件夹即可开始播放",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = onOpenSettings) { Text("去设置") }
        TextButton(onClick = onPlayUrl) { Text("播放网络链接") }
    }
}

@Composable
private fun ErrorState(message: String, onRetry: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("加载失败", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            message,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = onRetry) { Text("重试") }
    }
}
