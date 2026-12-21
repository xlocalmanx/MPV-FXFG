package com.lsfg.mpvplayer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lsfg.mpvplayer.data.CustomMacro
import com.lsfg.mpvplayer.data.FrameGenConfig
import com.lsfg.mpvplayer.data.SettingsStore
import com.lsfg.mpvplayer.data.WebDavConnection
import com.lsfg.mpvplayer.player.MpvConfManager
import com.lsfg.mpvplayer.util.DiagLog
import com.lsfg.mpvplayer.util.formatSize
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val vm: SettingsViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()

    var page by remember { mutableStateOf(0) }

    BackHandler {
        if (page != 0) page = 0 else onBack()
    }

    var mpvConf by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { mpvConf = vm.readMpvConf() }

    var showConnDialog by remember { mutableStateOf(false) }
    var editConn by remember { mutableStateOf<WebDavConnection?>(null) }
    var showMacroDialog by remember { mutableStateOf(false) }
    var editMacro by remember { mutableStateOf<CustomMacro?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: return@runCatching
                val n = vm.importMacrosJson(text)
                Toast.makeText(context, "已导入 $n 个宏", Toast.LENGTH_SHORT).show()
            }.onFailure { Toast.makeText(context, "导入失败：${it.message}", Toast.LENGTH_LONG).show() }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(vm.exportMacrosJson().toByteArray())
                }
                Toast.makeText(context, "已导出", Toast.LENGTH_SHORT).show()
            }.onFailure { Toast.makeText(context, "导出失败：${it.message}", Toast.LENGTH_LONG).show() }
        }
    }
    val configImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: return@runCatching
                val msg = vm.importConfigJson(text)
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }.onFailure { Toast.makeText(context, "导入失败：${it.message}", Toast.LENGTH_LONG).show() }
        }
    }
    val configExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(vm.exportConfigJson().toByteArray())
                }
                Toast.makeText(context, "配置已导出（不含 WebDAV 密码）", Toast.LENGTH_SHORT).show()
            }.onFailure { Toast.makeText(context, "导出失败：${it.message}", Toast.LENGTH_LONG).show() }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            vm.addLocalRoot(uri)
            Toast.makeText(context, "已添加本地文件夹", Toast.LENGTH_SHORT).show()
        }
    }
    var confIssues by remember { mutableStateOf<List<String>?>(null) }
    var confPendingReload by remember { mutableStateOf(false) }
    fun saveConf(reload: Boolean) {
        val issues = MpvConfManager.validate(mpvConf)
        if (issues.isNotEmpty()) {
            confIssues = issues
            confPendingReload = reload
            return
        }
        vm.saveMpvConf(mpvConf)
        if (reload) vm.reloadMpvCore()
        Toast.makeText(
            context,
            if (reload) "已保存并重载内核（当前播放已停止）" else "mpv.conf 已保存",
            Toast.LENGTH_SHORT,
        ).show()
    }
    var diagFiles by remember { mutableStateOf(DiagLog.files()) }
    var diagView by remember { mutableStateOf<String?>(null) }
    var diagAnalysis by remember { mutableStateOf(DiagLog.analyze()) }
    val diagExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(DiagLog.exportReport(context).toByteArray())
                }
                Toast.makeText(context, "诊断日志已导出", Toast.LENGTH_SHORT).show()
            }.onFailure { Toast.makeText(context, "导出失败：${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        TopAppBar(
            title = {
                Text(
                    when (page) {
                        1 -> "自定义宏"
                        2 -> "播放器配置"
                        3 -> "平滑插帧"
                        else -> "设置"
                    },
                )
            },
            navigationIcon = {
                if (page != 0) {
                    IconButton(onClick = { page = 0 }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回设置",
                        )
                    }
                }
            },
        )
        if (page == 0) LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp),
        ) {
            item { SectionHeader("外观") }
            item {
                SettingCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("动态色彩", fontWeight = FontWeight.Medium)
                            Text(
                                "Android 12+ 跟随壁纸取色",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.dynamicColor,
                            onCheckedChange = { vm.setTheme(it, state.darkMode) },
                        )
                    }
                }
            }
            item {
                SettingCard {
                    Text("主题", fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to "跟随系统", 1 to "深色", 2 to "浅色").forEach { (v, label) ->
                            FilterChip(
                                selected = state.darkMode == v,
                                onClick = { vm.setTheme(state.dynamicColor, v) },
                                label = { Text(label) },
                            )
                        }
                    }
                    TextButton(onClick = { vm.resetAppearanceDefaults() }) {
                        Text("恢复外观默认")
                    }
                }
            }

            item { SectionHeader("WebDAV 连接") }
            items(state.connections, key = { it.id }) { conn ->
                SettingCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(conn.name.ifBlank { conn.baseUrl }, fontWeight = FontWeight.Medium)
                            Text(
                                conn.baseUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (conn.anonymous) "匿名访问" else "Basic · ${conn.username}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        IconButton(onClick = { editConn = conn; showConnDialog = true }) {
                            Icon(Icons.Filled.Edit, contentDescription = "编辑")
                        }
                        IconButton(onClick = { vm.deleteConnection(conn.id) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "删除")
                        }
                    }
                }
            }
            item {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    OutlinedButton(onClick = { editConn = null; showConnDialog = true }) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text("添加连接")
                    }
                }
            }

            item { SectionHeader("本地媒体") }
            items(state.localRoots, key = { it.id }) { root ->
                SettingCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, contentDescription = null)
                        Spacer(Modifier.padding(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(root.name, fontWeight = FontWeight.Medium)
                            Text(
                                root.treeUri,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { vm.deleteLocalRoot(root.id) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "移除")
                        }
                    }
                }
            }
            item {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    OutlinedButton(onClick = { folderPicker.launch(null) }) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text("添加文件夹")
                    }
                }
            }

            item { SectionHeader("平滑插帧") }
            item {
                SettingCard {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { page = 3 },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("插帧与后处理", fontWeight = FontWeight.Medium)
                            Text(
                                frameGenSummary(state.frameGen),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.Filled.ChevronRight, contentDescription = null)
                    }
                    if (!state.framegenAvailable) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "FXFG 原生库未加载，插帧将回退为直通输出。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            item { SectionHeader("播放") }
            item {
                SettingCard {
                    SwitchRow(
                        title = "播完自动下一集",
                        subtitle = "同目录按名称顺序连播，仅限存在下一集时",
                        checked = state.autoNextEnabled,
                        onChange = { vm.setAutoNextEnabled(it) },
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("屏幕方向", fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    ChoiceChips(
                        options = listOf(
                            SettingsStore.ORIENTATION_AUTO to "跟随视频",
                            SettingsStore.ORIENTATION_SYSTEM to "跟随系统",
                            SettingsStore.ORIENTATION_LANDSCAPE to "横屏",
                            SettingsStore.ORIENTATION_PORTRAIT to "竖屏",
                        ),
                        selected = state.orientationMode,
                        onSelect = { vm.setOrientationMode(it) },
                    )
                    Spacer(Modifier.height(12.dp))
                    SwitchRow(
                        title = "后台继续播放音频",
                        subtitle = "关闭时切到后台自动暂停",
                        checked = state.backgroundPlayMode ==
                            SettingsStore.BACKGROUND_CONTINUE,
                        onChange = {
                            vm.setBackgroundPlayMode(
                                if (it) {
                                    SettingsStore.BACKGROUND_CONTINUE
                                } else {
                                    SettingsStore.BACKGROUND_PAUSE
                                },
                            )
                        },
                    )
                    TextButton(onClick = { vm.resetPlaybackDefaults() }) {
                        Text("恢复播放默认")
                    }
                }
            }
            item {
                SettingCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("实时帧率胶囊", fontWeight = FontWeight.Medium)
                            Text(
                                "播放时显示 源帧率→实际帧率，检测插帧是否生效",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.fpsOverlayEnabled,
                            onCheckedChange = { vm.setFpsOverlayEnabled(it) },
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("显示位置", fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    val positions = listOf(
                        listOf(
                            SettingsStore.FPS_POSITION_TOP_LEFT to "左上",
                            SettingsStore.FPS_POSITION_TOP_CENTER to "中上",
                            SettingsStore.FPS_POSITION_TOP_RIGHT to "右上",
                        ),
                        listOf(
                            SettingsStore.FPS_POSITION_BOTTOM_LEFT to "左下",
                            SettingsStore.FPS_POSITION_BOTTOM_CENTER to "中下",
                            SettingsStore.FPS_POSITION_BOTTOM_RIGHT to "右下",
                        ),
                    )
                    positions.forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (value, label) ->
                                FilterChip(
                                    selected = state.fpsOverlayPosition == value,
                                    onClick = { vm.setFpsOverlayPosition(value) },
                                    enabled = state.fpsOverlayEnabled,
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "示例：25→100 表示真实输入 25fps、FXFG 实际呈现 100fps；" +
                            "绿色表示输出高于输入，橙色表示呈现低于输入。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                SettingCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Memory, contentDescription = null)
                        Spacer(Modifier.padding(4.dp))
                        Text("帧生成后端", fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (state.framegenAvailable) {
                            "Frayxel (FXFG) Vulkan Compute 已加载（${state.framegenVersion}）"
                        } else {
                            "FXFG 原生库不可用"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.framegenAvailable) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                    Text(
                        "着色器：内置 SPIR-V，无需外部着色器或模型文件",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Frayxel 仅需 GPU 光流推理，模型与着色器已随原生库打包；当前为 SDR RGBA8 管线。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item { SectionHeader("高级") }
            item {
                SettingCard {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { page = 1 },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("自定义宏", fontWeight = FontWeight.Medium)
                            Text(
                                "Anime4K 等滤镜宏，支持导入与导出",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.Filled.ChevronRight, contentDescription = null)
                    }
                }
            }
            item {
                SettingCard {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { page = 2 },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("播放器配置 (mpv.conf)", fontWeight = FontWeight.Medium)
                            Text(
                                "编辑原始 mpv 配置并重载内核",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.Filled.ChevronRight, contentDescription = null)
                    }
                }
            }

            item { SectionHeader("备份与恢复") }
            item {
                SettingCard {
                    Text("导出/导入界面与播放配置", fontWeight = FontWeight.Medium)
                    Text(
                        "包含插帧、外观、播放行为与字幕偏好；不包含 WebDAV 密码。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            configImportLauncher.launch(arrayOf("application/json", "text/plain"))
                        }) { Text("导入配置") }
                        OutlinedButton(onClick = {
                            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                                .format(Date())
                            configExportLauncher.launch("lsfg-config-$stamp.json")
                        }) { Text("导出配置") }
                    }
                }
            }

            item { SectionHeader("诊断与崩溃日志") }
            item {
                SettingCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("运行状态", fontWeight = FontWeight.Medium)
                            Text(
                                DiagLog.statusLine(),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (DiagLog.previousRunCrashed()) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    val latest = diagFiles.firstOrNull()
                    Text(
                        if (latest != null) {
                            "最新日志：${latest.name} · ${formatSize(latest.length())}"
                        } else {
                            "暂无日志"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                diagFiles = DiagLog.files()
                                diagAnalysis = DiagLog.analyze()
                                DiagLog.latest()?.let { diagView = DiagLog.read(it) }
                            },
                            enabled = latest != null,
                        ) { Text("查看最新") }
                        OutlinedButton(
                            onClick = {
                                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                                diagExport.launch("lsfg-log-$stamp.txt")
                            },
                        ) { Text("导出全部") }
                        OutlinedButton(
                            onClick = {
                                val latestFile = DiagLog.latest()
                                if (latestFile != null) {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                        as ClipboardManager
                                    cm.setPrimaryClip(
                                        ClipData.newPlainText(
                                            "FXFG 日志",
                                            DiagLog.read(latestFile).takeLast(200_000),
                                        ),
                                    )
                                    Toast.makeText(context, "已复制最新日志", Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = latest != null,
                        ) { Text("复制最新") }
                        TextButton(
                            onClick = {
                                DiagLog.clearHistory()
                                diagFiles = DiagLog.files()
                                diagAnalysis = DiagLog.analyze()
                                Toast.makeText(context, "已清理历史日志", Toast.LENGTH_SHORT).show()
                            },
                        ) { Text("清理") }
                    }
                    Spacer(Modifier.height(4.dp))
                    if (DiagLog.previousRunCrashed()) {
                        Text(
                            "检测到上次异常退出，可导出或复制日志反馈。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(
                        "设备：${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · " +
                            "ABI ${Build.SUPPORTED_ABIS.joinToString()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "闪退后打开这里，点「导出全部」保存日志文件并反馈；日志已自动隐藏密码与请求头。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        diagAnalysis,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item { SectionHeader("关于") }
            item {
                SettingCard {
                    Text("FXFG MPV Player 1.0.3", fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "基于 libmpv 的 Material 3 播放器，支持 WebDAV、外挂字幕、Anime4K 宏与 Frayxel (FXFG) 插帧管线。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "第三方组件：libmpv (GPL-2.0+)、FFmpeg (GPL)、libplacebo (LGPL)、" +
                            "Anime4K (MIT/GPL)、OkHttp (Apache-2.0)、Jetpack Compose (Apache-2.0)。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (page == 1) LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp),
        ) {
            items(state.macros, key = { it.id }) { macro ->
                SettingCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(macro.label, fontWeight = FontWeight.Medium)
                                if (macro.isToggle) {
                                    Text(
                                        "  开关",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            Text(
                                macro.command.replace("\n", "  "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { vm.moveMacro(macro.id, true) }) {
                            Icon(Icons.Filled.ArrowUpward, contentDescription = "上移")
                        }
                        IconButton(onClick = { vm.moveMacro(macro.id, false) }) {
                            Icon(Icons.Filled.ArrowDownward, contentDescription = "下移")
                        }
                        IconButton(onClick = { editMacro = macro; showMacroDialog = true }) {
                            Icon(Icons.Filled.Edit, contentDescription = "编辑")
                        }
                        IconButton(onClick = { vm.deleteMacro(macro.id) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "删除")
                        }
                    }
                }
            }
            item {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = { editMacro = null; showMacroDialog = true }) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text("添加")
                    }
                    AssistChip(
                        onClick = {
                            importLauncher.launch(
                                arrayOf("application/json", "text/plain", "*/*"),
                            )
                        },
                        label = { Text("导入") },
                        leadingIcon = {
                            Icon(Icons.Filled.FileDownload, contentDescription = null)
                        },
                    )
                    AssistChip(
                        onClick = { exportLauncher.launch("lsfg_macros.json") },
                        label = { Text("导出") },
                        leadingIcon = {
                            Icon(Icons.Filled.FileUpload, contentDescription = null)
                        },
                    )
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }

        if (page == 2) LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp),
        ) {
            item {
                SettingCard {
                    Text("mpv.conf", fontWeight = FontWeight.Medium)
                    Text(
                        vm.mpvConfPath(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = mpvConf,
                        onValueChange = { mpvConf = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        minLines = 8,
                        maxLines = 16,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { saveConf(false) }) { Text("保存") }
                        TextButton(onClick = {
                            mpvConf = vm.resetMpvConf()
                            Toast.makeText(context, "已恢复默认配置", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Filled.Restore, contentDescription = null)
                            Text("恢复默认")
                        }
                    }
                    TextButton(onClick = { saveConf(true) }) { Text("保存并重载内核") }
                    Text(
                        "保存后下次播放自动生效；重载内核会立即重建 mpv，并停止当前播放。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }

        if (page == 3) LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp),
        ) {
            item {
                FrameGenSettingsContent(
                    cfg = state.frameGen,
                    onChange = { vm.applyFrameGen(it) },
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showConnDialog) {
        ConnectionDialog(
            existing = editConn,
            testing = state.testing,
            testMessage = state.testMessage,
            onTest = { name, url, user, pass, anon ->
                val tmp = WebDavConnection(
                    id = editConn?.id ?: "tmp",
                    name = name,
                    baseUrl = if (url.contains("://")) url else "https://$url",
                    username = user,
                    anonymous = anon,
                )
                vm.testConnection(tmp, pass)
            },
            onDismiss = { showConnDialog = false; vm.clearTestMessage() },
            onSave = { name, url, user, pass, anon ->
                vm.saveConnection(editConn, name, url, user, pass, anon)
                showConnDialog = false
            },
        )
    }

    if (showMacroDialog) {
        MacroDialog(
            existing = editMacro,
            onDismiss = { showMacroDialog = false },
            onSave = { label, command, toggle, prop ->
                vm.saveMacro(editMacro, label, command, toggle, prop)
                showMacroDialog = false
            },
        )
    }

    confIssues?.let { issues ->
        AlertDialog(
            onDismissRequest = { confIssues = null },
            title = { Text("配置可能有问题") },
            text = {
                Column {
                    issues.forEach { msg -> Text("• $msg", style = MaterialTheme.typography.bodySmall) }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "仍要保存吗？危险项会在保存时自动修正。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val reload = confPendingReload
                    confIssues = null
                    vm.saveMpvConf(mpvConf)
                    if (reload) vm.reloadMpvCore()
                    Toast.makeText(
                        context,
                        if (reload) "已保存并重载内核" else "mpv.conf 已保存",
                        Toast.LENGTH_SHORT,
                    ).show()
                }) { Text("仍然保存") }
            },
            dismissButton = {
                TextButton(onClick = { confIssues = null }) { Text("返回修改") }
            },
        )
    }

    diagView?.let { text ->
        AlertDialog(
            onDismissRequest = { diagView = null },
            title = { Text("诊断日志") },
            text = {
                SelectionContainer {
                    Text(
                        text.takeLast(200_000),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { diagView = null }) { Text("关闭") }
            },
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

private fun frameGenSummary(cfg: FrameGenConfig): String {
    if (!cfg.enabled) return "已关闭 · 点击进入 Frayxel 设置"
    val parts = mutableListOf<String>()
    parts += if (cfg.fillDisplay) "自动倍率" else "${cfg.multiplier}×"
    parts += if (cfg.halfFlow) "半分辨率光流" else "全分辨率光流"
    if (cfg.performanceMode) parts += "性能着色器"
    if (cfg.wideMotion) parts += "宽域运动"
    if (cfg.gpuTiming) parts += "GPU 计时"
    if (cfg.bypass) parts += "直通"
    return "已启用 · " + parts.joinToString(" · ")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceChips(
    options: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (value, label) ->
            FilterChip(
                selected = selected == value,
                onClick = { onSelect(value) },
                enabled = enabled,
                label = { Text(label) },
            )
        }
    }
}

@Composable
private fun FrameGenSettingsContent(
    cfg: FrameGenConfig,
    onChange: (FrameGenConfig) -> Unit,
) {
    Column {
        SectionHeader("Frayxel 帧生成")
        SettingCard {
            SwitchRow(
                title = "启用插帧（Frayxel FXFG）",
                subtitle = "mpv 输出到离屏 Surface，由 Frayxel Vulkan 生成过渡帧后呈现",
                checked = cfg.enabled,
                onChange = { onChange(cfg.copy(enabled = it)) },
            )
            Spacer(Modifier.height(10.dp))
            Text("输出倍率", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            ChoiceChips(
                options = listOf(
                    0 to "自动补满",
                    2 to "2×",
                    3 to "3×",
                    4 to "4×",
                    5 to "5×",
                    6 to "6×",
                ),
                selected = if (cfg.fillDisplay) 0 else cfg.multiplier,
                enabled = cfg.enabled,
                onSelect = { value ->
                    if (value == 0) {
                        onChange(cfg.copy(fillDisplay = true))
                    } else {
                        onChange(cfg.copy(fillDisplay = false, multiplier = value))
                    }
                },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "自动补满按源帧率与屏幕刷新率选择 2×~6×；固定倍率按所选值运行。Frayxel 原生流上限为 6×。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text("着色器变体", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            ChoiceChips(
                options = listOf(
                    false to "标准 FXRT_STANDARD",
                    true to "性能 FXRT_PERFORMANCE",
                ),
                selected = cfg.performanceMode,
                enabled = cfg.enabled,
                onSelect = { onChange(cfg.copy(performanceMode = it)) },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "性能变体使用轻量光流估算与融合着色器，GPU 负载更低；标准变体画质最好。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionHeader("Frayxel 光流选项")
        SettingCard {
            Text("光流分辨率", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            ChoiceChips(
                options = listOf(
                    true to "半分辨率 FXRT_HALF_FLOW",
                    false to "全分辨率",
                ),
                selected = cfg.halfFlow,
                enabled = cfg.enabled,
                onSelect = { onChange(cfg.copy(halfFlow = it)) },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "半分辨率只将运动估计减半，颜色仍按全分辨率采样，能明显降低 GPU 负载。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            SwitchRow(
                title = "宽域运动 FXRT_WIDE_MOTION",
                subtitle = "强制启用长距离搜索，快速平移画面更稳定；标准全分辨率 6 级金字塔已自动启用。",
                checked = cfg.wideMotion,
                enabled = cfg.enabled,
                onChange = { onChange(cfg.copy(wideMotion = it)) },
            )
            Spacer(Modifier.height(10.dp))
            SwitchRow(
                title = "GPU 计时 FXRT_TIMING",
                subtitle = "记录光流与融合阶段 GPU 耗时，用于诊断；会占用时间戳查询并略微增加开销。",
                checked = cfg.gpuTiming,
                enabled = cfg.enabled,
                onChange = { onChange(cfg.copy(gpuTiming = it)) },
            )
        }

        SectionHeader("诊断与兼容")
        SettingCard {
            SwitchRow(
                title = "直通对比（Bypass）",
                subtitle = "跳过 Frayxel 生成，只显示最新真实帧，用于 A/B 对比",
                checked = cfg.bypass,
                onChange = { onChange(cfg.copy(bypass = it)) },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "FXFG 当前仅支持 SDR RGBA8 + FXRT_FLOW；HDR/SCRGB、FP16 着色器、" +
                    "CPU/NPU/GPU 后处理与模型 2× 均未接入。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ConnectionDialog(
    existing: WebDavConnection?,
    testing: Boolean,
    testMessage: String?,
    onTest: (String, String, String, String, Boolean) -> Unit,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String?, Boolean) -> Unit,
) {
    var name by remember(existing?.id) { mutableStateOf(existing?.name ?: "") }
    var url by remember(existing?.id) { mutableStateOf(existing?.baseUrl ?: "") }
    var user by remember(existing?.id) { mutableStateOf(existing?.username ?: "") }
    var pass by remember(existing?.id) { mutableStateOf("") }
    var anon by remember(existing?.id) { mutableStateOf(existing?.anonymous ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "添加 WebDAV 连接" else "编辑连接") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("服务器地址 (以 / 结尾)") },
                    placeholder = { Text("https://example.com/dav/") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("匿名访问", modifier = Modifier.weight(1f))
                    Switch(checked = anon, onCheckedChange = { anon = it })
                }
                if (!anon) {
                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        label = { Text("用户名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = pass,
                        onValueChange = { pass = it },
                        label = { Text("密码") },
                        placeholder = {
                            if (existing != null) Text("留空则不修改") else Text("")
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (testMessage != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        testMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (testMessage.startsWith("OK")) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(name, url, user, pass.ifBlank { null }, anon)
                },
                enabled = name.isNotBlank() && url.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onTest(name, url, user, pass, anon) }, enabled = !testing) {
                    Text(if (testing) "测试中…" else "测试")
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

@Composable
private fun MacroDialog(
    existing: CustomMacro?,
    onDismiss: () -> Unit,
    onSave: (String, String, Boolean, String?) -> Unit,
) {
    var label by remember(existing?.id) { mutableStateOf(existing?.label ?: "") }
    var command by remember(existing?.id) { mutableStateOf(existing?.command ?: "") }
    var toggle by remember(existing?.id) { mutableStateOf(existing?.isToggle ?: false) }
    var prop by remember(existing?.id) { mutableStateOf(existing?.toggleProperty ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "添加宏" else "编辑宏") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("按钮名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    label = { Text("mpv 命令（每行一条）") },
                    placeholder = { Text("change-list glsl-shaders add \"~~/shaders/Anime4K/...\"") },
                    minLines = 4,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("开关型宏", modifier = Modifier.weight(1f))
                    Switch(checked = toggle, onCheckedChange = { toggle = it })
                }
                if (toggle) {
                    OutlinedTextField(
                        value = prop,
                        onValueChange = { prop = it },
                        label = { Text("绑定属性 (如 glsl-shaders)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(label, command, toggle, prop) },
                enabled = label.isNotBlank() && command.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
