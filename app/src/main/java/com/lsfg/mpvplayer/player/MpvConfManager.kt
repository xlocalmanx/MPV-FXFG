package com.lsfg.mpvplayer.player

import android.content.Context
import java.io.File

/**
 * Manages the user editable mpv.conf (kept in the app private mpv config dir).
 * The config is loaded by libmpv on init because MpvController sets
 * `config-dir` + `config=yes` before mpv_initialize().
 */
object MpvConfManager {

    private const val PREFS = "lsfg_prefs"
    private const val KEY_OSD_LEVEL_MIGRATED = "mpv_osd_level_migrated"

    val defaultConfig: String = """
        # ============================================================
        #  FXFG MPV Player - mpv.conf
        #  修改后可在 设置 -> 播放器配置 中保存并重载内核。
        #  这里可以覆盖界面、解码、缓存、请求头等几乎所有 mpv 选项。
        # ============================================================

        # --- 视频输出（Android 默认使用 GLES；如需 Vulkan 可改为 gpu-next）---
        vo=gpu
        gpu-context=android
        hwdec=mediacodec

        # --- 窗口 / OSD（本播放器使用 Compose 控件，但宏需要 OSD 文本）---
        # force-window 必须为 no：Android 的 gpu-context 在没有 Surface(wid)
        # 时创建窗口会触发 libmpv 的 assert 并导致进程 abort（闪退）。
        # osd-level 必须 >= 1，否则 show-text 和 stats 统计页不会显示；
        # osc 仍关闭，因此只会出现文字消息/统计，不会出现完整播放器 OSD。
        force-window=no
        keep-open=yes
        idle=yes
        osc=no
        osd-level=1
        input-default-bindings=no
        input-vo-keyboard=no

        # --- 字幕 / 音轨 ---
        sub-auto=no
        audio-file-auto=no

        # --- 缓存 ---
        cache=yes
        demuxer-max-bytes=128MiB
        demuxer-readahead-secs=30

        # --- 其它 ---
        screenshot-format=png
        ytdl=no

        # --- 自定义请求头（多个用逗号分隔；Authorization 由 WebDAV 自动追加）---
        #http-header-fields=User-Agent: FXFG-MPV
    """.trimIndent() + "\n"

    fun dir(context: Context): File = File(context.filesDir, "mpv").apply { mkdirs() }
    fun file(context: Context): File = File(dir(context), "mpv.conf")

    fun ensureDefault(context: Context) {
        val f = file(context)
        if (!f.exists()) f.writeText(defaultConfig)
        sanitize(context)
        migrateOsdLevel(context)
    }

    /**
     * force-window=yes makes libmpv create a video output during idle, before
     * the Android Surface (wid) is attached. mpv's android_common.c asserts
     * `WinID != 0 && != -1`, so this aborts the process. Migrate any existing
     * config to force-window=no.
     */
    private fun sanitize(context: Context) {
        val f = file(context)
        val text = runCatching { f.readText() }.getOrNull() ?: return
        val fixed = sanitizeText(text)
        if (fixed != text) runCatching { f.writeText(fixed) }
    }

    private fun sanitizeText(text: String): String =
        Regex("(?m)^(\\s*)(?:--)?force-window\\s*=.*$")
            .replace(text) { m -> "${m.groupValues[1]}force-window=no" }

    /**
     * Older builds shipped osd-level=0, which silently disabled show-text and
     * the stats page used by macros. Upgrade that default once, but keep any
     * later user choice (including 0) untouched.
     */
    private fun migrateOsdLevel(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_OSD_LEVEL_MIGRATED, false)) return
        val f = file(context)
        val text = runCatching { f.readText() }.getOrNull() ?: return
        val fixed = Regex("(?m)^(\\s*)(?:--)?osd-level\\s*=\\s*0\\s*(?:#.*)?$")
            .replace(text) { m -> "${m.groupValues[1]}osd-level=1" }
        if (fixed != text) runCatching { f.writeText(fixed) }
        prefs.edit().putBoolean(KEY_OSD_LEVEL_MIGRATED, true).apply()
    }

    fun validate(text: String): List<String> {
        val issues = mutableListOf<String>()
        text.lines().forEachIndexed { index, raw ->
            val lineNo = index + 1
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val body = line.removePrefix("--")
            val eq = body.indexOf('=')
            if (eq <= 0 || body.substring(0, eq).isBlank()) {
                issues += "第 $lineNo 行：应为 key=value 格式"
                return@forEachIndexed
            }
            val key = body.substring(0, eq).trim()
            val value = body.substring(eq + 1).trim().lowercase()
            if (key == "force-window" && value !in setOf("no", "false", "0")) {
                issues += "第 $lineNo 行：force-window=$value 可能导致 Android 闪退，将被强制改为 no"
            }
            if (key == "vo" && value == "libmpv") {
                issues += "第 $lineNo 行：vo=libmpv 不适用于本播放器"
            }
        }
        return issues
    }

    fun read(context: Context): String {
        val f = file(context)
        ensureDefault(context)
        return runCatching { f.readText() }.getOrDefault(defaultConfig)
    }

    fun save(context: Context, text: String) {
        ensureDefault(context)
        file(context).writeText(sanitizeText(text))
    }

    fun reset(context: Context) {
        dir(context)
        file(context).writeText(defaultConfig)
    }

    fun mentions(text: String, key: String): Boolean {
        val re = Regex("(?m)^\\s*(?:--)?${Regex.escape(key)}\\s*=")
        return re.containsMatchIn(text)
    }

    /** Collects user supplied http-header-fields from mpv.conf (comma separated). */
    fun userHeaderFields(context: Context): String {
        val text = read(context)
        return text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val l = line.removePrefix("--")
                if (l.startsWith("http-header-fields=")) l.substringAfter('=') else null
            }
            .map { it.trim().removeSurrounding("\"").removeSurrounding("'") }
            .filter { it.isNotBlank() }
            .joinToString(",")
    }

}
