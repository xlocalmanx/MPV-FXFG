package com.lsfg.mpvplayer.data

import android.content.Context
import android.content.SharedPreferences
import okhttp3.Credentials
import org.json.JSONArray
import org.json.JSONObject

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("lsfg_prefs", Context.MODE_PRIVATE)

    // ---------------- WebDAV connections ----------------
    fun connections(): List<WebDavConnection> {
        val raw = prefs.getString(KEY_CONNECTIONS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                WebDavConnection(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    baseUrl = o.optString("baseUrl"),
                    username = o.optString("username"),
                    encryptedPassword = o.optString("encryptedPassword"),
                    anonymous = o.optBoolean("anonymous", false),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveConnections(list: List<WebDavConnection>) {
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("baseUrl", c.baseUrl)
                    put("username", c.username)
                    put("encryptedPassword", c.encryptedPassword)
                    put("anonymous", c.anonymous)
                },
            )
        }
        prefs.edit().putString(KEY_CONNECTIONS, arr.toString()).apply()
    }

    fun upsertConnection(conn: WebDavConnection) {
        val list = connections().toMutableList()
        val idx = list.indexOfFirst { it.id == conn.id }
        if (idx >= 0) list[idx] = conn else list.add(conn)
        saveConnections(list)
    }

    fun deleteConnection(id: String) {
        saveConnections(connections().filterNot { it.id == id })
        if (lastConnectionId() == id) setLastConnectionId(null)
    }

    fun lastConnectionId(): String? = prefs.getString(KEY_LAST_CONN, null)
    fun setLastConnectionId(id: String?) {
        prefs.edit().putString(KEY_LAST_CONN, id).apply()
    }

    fun passwordOf(conn: WebDavConnection): String = Crypto.decrypt(conn.encryptedPassword)

    fun lastSourceKey(): String? = prefs.getString(KEY_LAST_SOURCE, null)
    fun setLastSourceKey(key: String?) {
        prefs.edit().putString(KEY_LAST_SOURCE, key).apply()
    }

    // ---------------- Local media roots (SAF) ----------------
    fun localRoots(): List<LocalRoot> {
        val raw = prefs.getString(KEY_LOCAL_ROOTS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                LocalRoot(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    treeUri = o.optString("treeUri"),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveLocalRoots(list: List<LocalRoot>) {
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("name", r.name)
                    put("treeUri", r.treeUri)
                },
            )
        }
        prefs.edit().putString(KEY_LOCAL_ROOTS, arr.toString()).apply()
    }

    fun upsertLocalRoot(root: LocalRoot) {
        val list = localRoots().toMutableList()
        val idx = list.indexOfFirst { it.id == root.id || it.treeUri == root.treeUri }
        if (idx >= 0) list[idx] = root else list.add(root)
        saveLocalRoots(list)
    }

    fun deleteLocalRoot(id: String) {
        saveLocalRoots(localRoots().filterNot { it.id == id })
        if (lastSourceKey() == "l:$id") setLastSourceKey(null)
    }

    // ---------------- Custom macros ----------------
    fun macros(): List<CustomMacro> {
        val raw = prefs.getString(KEY_MACROS, null)
        if (raw == null) {
            val defaults = defaultMacros()
            saveMacros(defaults)
            prefs.edit().putInt(KEY_MACROS_PRESET_VERSION, MACROS_PRESET_VERSION).apply()
            return defaults
        }
        val list = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                CustomMacro(
                    id = o.optInt("id"),
                    label = o.optString("label"),
                    command = o.optString("command"),
                    isToggle = o.optBoolean("isToggle", false),
                    toggleProperty = o.optString("toggleProperty").ifBlank { null },
                    sortOrder = o.optInt("sortOrder", i),
                )
            }.sortedBy { it.sortOrder }
        }.getOrDefault(defaultMacros())
        return ensureMacroPresets(list)
    }

    private fun ensureMacroPresets(list: List<CustomMacro>): List<CustomMacro> {
        val version = prefs.getInt(KEY_MACROS_PRESET_VERSION, 0)
        if (version >= MACROS_PRESET_VERSION) return list
        val merged = list.toMutableList()
        var nextId = (merged.maxOfOrNull { it.id } ?: 0) + 1

        fun addIfMissing(preset: CustomMacro) {
            val labels = merged.map { it.label }.toSet()
            val commands = merged.map { normalizeMacroCommand(it.command) }.toSet()
            if (preset.label !in labels &&
                normalizeMacroCommand(preset.command) !in commands
            ) {
                merged.add(preset.copy(id = nextId++, sortOrder = merged.size))
            }
        }

        if (version < 1) {
            defaultMacros()
                .filter { it.label == "查看着色器" || it.label == "mpv 信息" }
                .forEach(::addIfMissing)
        }
        if (version < 2) {
            val oldLabels = setOf("Anime4K 快速", "Anime4K 清晰")
            val oldCommands = setOf(
                normalizeMacroCommand(
                    """
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Clamp_Highlights.glsl"
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Upscale_CNN_x2_S.glsl"
                    """.trimIndent(),
                ),
                normalizeMacroCommand(
                    """
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Clamp_Highlights.glsl"
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Restore_CNN_S.glsl"
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Upscale_CNN_x2_S.glsl"
                    """.trimIndent(),
                ),
            )
            merged.removeAll {
                it.label in oldLabels && normalizeMacroCommand(it.command) in oldCommands
            }
            defaultMacros().firstOrNull { it.label == "Anime4K" }?.let { anime ->
                val labels = merged.map { it.label }.toSet()
                val commands = merged.map { normalizeMacroCommand(it.command) }.toSet()
                if (anime.label !in labels &&
                    normalizeMacroCommand(anime.command) !in commands
                ) {
                    merged.add(0, anime.copy(id = nextId++, sortOrder = 0))
                }
            }
        }
        val normalized = merged.mapIndexed { i, m -> m.copy(sortOrder = i) }
        saveMacros(normalized)
        prefs.edit().putInt(KEY_MACROS_PRESET_VERSION, MACROS_PRESET_VERSION).apply()
        return normalized
    }

    private fun normalizeMacroCommand(command: String): String =
        command.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    fun saveMacros(list: List<CustomMacro>) {
        val arr = JSONArray()
        list.forEach { m ->
            arr.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("label", m.label)
                    put("command", m.command)
                    put("isToggle", m.isToggle)
                    put("toggleProperty", m.toggleProperty ?: "")
                    put("sortOrder", m.sortOrder)
                },
            )
        }
        prefs.edit().putString(KEY_MACROS, arr.toString()).apply()
    }

    fun nextMacroId(): Int = (macros().maxOfOrNull { it.id } ?: 0) + 1

    // ---------------- Frame generation ----------------
    fun frameGen(): FrameGenConfig = FrameGenConfig(
        enabled = prefs.getBoolean(KEY_FG_ENABLED, false),
        multiplier = prefs.getInt(KEY_FG_MULT, 2).coerceIn(2, 6),
        fillDisplay = prefs.getBoolean(KEY_FG_FILL, true),
        halfFlow = prefs.getFloat(KEY_FG_FLOW, 0.5f) <= 0.5f,
        performanceMode = prefs.getBoolean(KEY_FG_PERF, false),
        wideMotion = prefs.getBoolean(KEY_FG_WIDE, false),
        gpuTiming = prefs.getBoolean(KEY_FG_GPU_TIMING, false),
        bypass = prefs.getBoolean(KEY_FG_BYPASS, false),
    )

    fun saveFrameGen(cfg: FrameGenConfig) {
        prefs.edit()
            .putBoolean(KEY_FG_ENABLED, cfg.enabled)
            .putInt(KEY_FG_MULT, cfg.multiplier.coerceIn(2, 6))
            .putBoolean(KEY_FG_FILL, cfg.fillDisplay)
            .putFloat(KEY_FG_FLOW, if (cfg.halfFlow) 0.5f else 1f)
            .putBoolean(KEY_FG_PERF, cfg.performanceMode)
            .putBoolean(KEY_FG_WIDE, cfg.wideMotion)
            .putBoolean(KEY_FG_GPU_TIMING, cfg.gpuTiming)
            .putBoolean(KEY_FG_BYPASS, cfg.bypass)
            .apply()
    }

    // ---------------- Playback history ----------------
    fun history(): List<HistoryEntry> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val url = o.optString("url")
                if (url.isBlank()) return@mapNotNull null
                HistoryEntry(
                    title = o.optString("title"),
                    url = url,
                    sourceKey = o.optString("sourceKey"),
                    position = o.optDouble("position", 0.0),
                    duration = o.optDouble("duration", 0.0),
                    updatedAt = o.optLong("updatedAt", 0L),
                )
            }.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
    }

    private fun saveHistory(list: List<HistoryEntry>) {
        val arr = JSONArray()
        list.take(120).forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("title", e.title)
                    put("url", e.url)
                    put("sourceKey", e.sourceKey)
                    put("position", e.position)
                    put("duration", e.duration)
                    put("updatedAt", e.updatedAt)
                },
            )
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun recordHistory(entry: HistoryEntry) {
        val list = history()
        val existing = list.firstOrNull { it.url == entry.url }
        val merged = entry.copy(
            position = if (entry.position > 0.0) entry.position else (existing?.position ?: 0.0),
            duration = if (entry.duration > 0.0) entry.duration else (existing?.duration ?: 0.0),
            updatedAt = System.currentTimeMillis(),
        )
        val updated = list.filterNot { it.url == entry.url }.toMutableList()
        updated.add(0, merged)
        saveHistory(updated)
    }

    fun updateHistoryPosition(url: String, position: Double, duration: Double) {
        val list = history()
        val idx = list.indexOfFirst { it.url == url }
        if (idx < 0) return
        val updated = list.toMutableList()
        updated[idx] = updated[idx].copy(
            position = position.coerceAtLeast(0.0),
            duration = if (duration > 0) duration else updated[idx].duration,
            updatedAt = System.currentTimeMillis(),
        )
        saveHistory(updated)
    }

    fun removeHistory(url: String) {
        saveHistory(history().filterNot { it.url == url })
    }

    fun clearHistory() {
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    fun headersForSourceKey(key: String?): Map<String, String> {
        if (key.isNullOrBlank() || !key.startsWith("w:")) return emptyMap()
        val id = key.removePrefix("w:")
        val conn = connections().firstOrNull { it.id == id } ?: return emptyMap()
        if (conn.anonymous || conn.username.isBlank()) return emptyMap()
        return mapOf(
            "Authorization" to Credentials.basic(
                conn.username,
                passwordOf(conn),
                Charsets.UTF_8,
            ),
        )
    }

    // ---------------- Frame rate overlay ----------------
    fun fpsOverlayEnabled(): Boolean = prefs.getBoolean(KEY_FPS_OVERLAY, true)

    fun setFpsOverlayEnabled(v: Boolean) {
        prefs.edit().putBoolean(KEY_FPS_OVERLAY, v).apply()
    }

    fun fpsOverlayPosition(): String =
        prefs.getString(KEY_FPS_OVERLAY_POS, FPS_POSITION_TOP_RIGHT) ?: FPS_POSITION_TOP_RIGHT

    fun setFpsOverlayPosition(v: String) {
        prefs.edit().putString(KEY_FPS_OVERLAY_POS, v).apply()
    }

    // ---------------- Playback behaviour ----------------
    fun autoNextEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_NEXT, true)
    fun setAutoNextEnabled(v: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_NEXT, v).apply()
    }

    fun orientationMode(): String =
        prefs.getString(KEY_ORIENTATION, ORIENTATION_AUTO) ?: ORIENTATION_AUTO
    fun setOrientationMode(v: String) {
        prefs.edit().putString(KEY_ORIENTATION, v).apply()
    }

    fun backgroundPlayMode(): String =
        prefs.getString(KEY_BACKGROUND_PLAY, BACKGROUND_PAUSE) ?: BACKGROUND_PAUSE
    fun setBackgroundPlayMode(v: String) {
        prefs.edit().putString(KEY_BACKGROUND_PLAY, v).apply()
    }

    fun subDelay(): Double = prefs.getFloat(KEY_SUB_DELAY, 0f).toDouble()
    fun setSubDelay(v: Double) {
        prefs.edit().putFloat(KEY_SUB_DELAY, v.toFloat()).apply()
    }

    fun subFontSize(): Double = prefs.getFloat(KEY_SUB_FONT_SIZE, -1f).toDouble()
    fun setSubFontSize(v: Double) {
        prefs.edit().putFloat(KEY_SUB_FONT_SIZE, v.toFloat()).apply()
    }

    fun savedTracks(url: String): TrackMemory? {
        val raw = prefs.getString(KEY_TRACK_MEMORY, null) ?: return null
        return runCatching {
            val o = JSONObject(raw).optJSONObject(url) ?: return null
            TrackMemory(
                sid = o.optString("sid").takeIf { it.isNotEmpty() },
                aid = o.optString("aid").takeIf { it.isNotEmpty() },
            )
        }.getOrNull()
    }

    fun setSavedSubtitle(url: String, sid: String?) {
        updateSavedTracks(url) { it.copy(sid = sid) }
    }

    fun setSavedAudio(url: String, aid: String?) {
        updateSavedTracks(url) { it.copy(aid = aid) }
    }

    private fun updateSavedTracks(url: String, transform: (TrackMemory) -> TrackMemory) {
        val raw = prefs.getString(KEY_TRACK_MEMORY, null)
        val root = runCatching { JSONObject(raw ?: "{}") }.getOrElse { JSONObject() }
        val prevObj = root.optJSONObject(url)
        val prev = TrackMemory(
            sid = prevObj?.optString("sid")?.takeIf { it.isNotEmpty() },
            aid = prevObj?.optString("aid")?.takeIf { it.isNotEmpty() },
        )
        val next = transform(prev)
        if (next.sid == null && next.aid == null) {
            root.remove(url)
        } else {
            val out = JSONObject()
            next.sid?.let { out.put("sid", it) }
            next.aid?.let { out.put("aid", it) }
            root.put(url, out)
        }
        prefs.edit().putString(KEY_TRACK_MEMORY, root.toString()).apply()
    }

    // ---------------- Theme ----------------
    fun dynamicColor(): Boolean = prefs.getBoolean(KEY_DYNAMIC, true)
    fun setDynamicColor(v: Boolean) = prefs.edit().putBoolean(KEY_DYNAMIC, v).apply()
    fun darkMode(): Int = prefs.getInt(KEY_DARK, 0)
    fun setDarkMode(v: Int) = prefs.edit().putInt(KEY_DARK, v).apply()

    companion object {
        private const val KEY_CONNECTIONS = "connections"
        private const val KEY_LAST_CONN = "last_conn"
        private const val KEY_LOCAL_ROOTS = "local_roots"
        private const val KEY_LAST_SOURCE = "last_source"
        private const val KEY_MACROS = "macros"
        private const val KEY_MACROS_PRESET_VERSION = "macros_preset_version"
        private const val MACROS_PRESET_VERSION = 2
        private const val KEY_FG_ENABLED = "fg_enabled"
        private const val KEY_FG_BACKEND = "fg_backend"
        private const val KEY_FG_MULT = "fg_mult"
        private const val KEY_FG_FLOW = "fg_flow"
        private const val KEY_FG_PERF = "fg_perf"
        private const val KEY_FG_FILL = "fg_fill"
        private const val KEY_FG_HDR = "fg_hdr"
        private const val KEY_FG_ANTI = "fg_anti"
        private const val KEY_FG_FP16 = "fg_fp16"
        private const val KEY_FG_NPU = "fg_npu"
        private const val KEY_FG_NPU_PRESET = "fg_npu_preset"
        private const val KEY_FG_NPU_UPSCALE = "fg_npu_upscale"
        private const val KEY_FG_NPU_AMOUNT = "fg_npu_amount"
        private const val KEY_FG_NPU_RADIUS = "fg_npu_radius"
        private const val KEY_FG_NPU_THRESHOLD = "fg_npu_threshold"
        private const val KEY_FG_NPU_FP16 = "fg_npu_fp16"
        private const val KEY_FG_CPU = "fg_cpu"
        private const val KEY_FG_CPU_PRESET = "fg_cpu_preset"
        private const val KEY_FG_CPU_STRENGTH = "fg_cpu_strength"
        private const val KEY_FG_CPU_SATURATION = "fg_cpu_saturation"
        private const val KEY_FG_CPU_VIBRANCE = "fg_cpu_vibrance"
        private const val KEY_FG_CPU_VIGNETTE = "fg_cpu_vignette"
        private const val KEY_FG_GPU = "fg_gpu"
        private const val KEY_FG_GPU_STAGE = "fg_gpu_stage"
        private const val KEY_FG_GPU_METHOD = "fg_gpu_method"
        private const val KEY_FG_GPU_UPSCALE = "fg_gpu_upscale"
        private const val KEY_FG_GPU_SHARPNESS = "fg_gpu_sharpness"
        private const val KEY_FG_GPU_STRENGTH = "fg_gpu_strength"
        private const val KEY_FG_TARGET_FPS = "fg_target_fps"
        private const val KEY_FG_EMA = "fg_ema"
        private const val KEY_FG_OUTLIER = "fg_outlier"
        private const val KEY_FG_SLACK = "fg_slack"
        private const val KEY_FG_QUEUE = "fg_queue"
        private const val KEY_FG_BYPASS = "fg_bypass"
        private const val KEY_FG_SHIZUKU = "fg_shizuku"
        private const val KEY_FG_WIDE = "fg_wide_motion"
        private const val KEY_FG_GPU_TIMING = "fg_gpu_timing"
        private const val KEY_HISTORY = "history"
        private const val KEY_FPS_OVERLAY = "fps_overlay"
        private const val KEY_FPS_OVERLAY_POS = "fps_overlay_pos"

        const val FPS_POSITION_TOP_LEFT = "top_left"
        const val FPS_POSITION_TOP_CENTER = "top_center"
        const val FPS_POSITION_TOP_RIGHT = "top_right"
        const val FPS_POSITION_BOTTOM_LEFT = "bottom_left"
        const val FPS_POSITION_BOTTOM_CENTER = "bottom_center"
        const val FPS_POSITION_BOTTOM_RIGHT = "bottom_right"
        private const val KEY_AUTO_NEXT = "auto_next"
        private const val KEY_ORIENTATION = "orientation_mode"
        private const val KEY_BACKGROUND_PLAY = "background_play"
        const val BACKGROUND_PAUSE = "pause"
        const val BACKGROUND_CONTINUE = "continue_audio"
        private const val KEY_SUB_DELAY = "sub_delay"
        private const val KEY_SUB_FONT_SIZE = "sub_font_size"
        private const val KEY_TRACK_MEMORY = "track_memory"
        const val ORIENTATION_AUTO = "auto"
        const val ORIENTATION_SYSTEM = "system"
        const val ORIENTATION_LANDSCAPE = "landscape"
        const val ORIENTATION_PORTRAIT = "portrait"
        private const val KEY_DYNAMIC = "dynamic_color"
        private const val KEY_DARK = "dark_mode"

        fun defaultMacros(): List<CustomMacro> = listOf(
            CustomMacro(
                id = 1,
                label = "Anime4K",
                isToggle = true,
                toggleProperty = "glsl-shaders",
                sortOrder = 0,
                command = """
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Clamp_Highlights.glsl"
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Restore_CNN_S.glsl"
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Upscale_Denoise_CNN_x2_S.glsl"
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_AutoDownscalePre_x2.glsl"
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Deblur_DoG.glsl"
                    show-text "Anime4K已开启"
                """.trimIndent(),
            ),
            CustomMacro(
                id = 3,
                label = "降噪",
                isToggle = true,
                toggleProperty = "glsl-shaders",
                sortOrder = 2,
                command = """
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Clamp_Highlights.glsl"
                    change-list glsl-shaders add "~~/shaders/Anime4K/Anime4K_Denoise_Bilateral_Median.glsl"
                """.trimIndent(),
            ),
            CustomMacro(
                id = 4,
                label = "清除滤镜",
                sortOrder = 3,
                command = "change-list glsl-shaders clr \"\"",
            ),
            CustomMacro(
                id = 5,
                label = "截图",
                sortOrder = 4,
                command = "screenshot",
            ),
            CustomMacro(
                id = 6,
                label = "循环当前",
                sortOrder = 5,
                command = "cycle loop-file",
            ),
            CustomMacro(
                id = 7,
                label = "查看着色器",
                sortOrder = 6,
                command = """expand-properties show-text "着色器: ${'$'}{glsl-shaders}" 5000""",
            ),
            CustomMacro(
                id = 8,
                label = "mpv 信息",
                sortOrder = 7,
                command = "script-binding stats/display-stats-toggle",
            ),
        ).mapIndexed { i, m -> m.copy(sortOrder = i) }
    }
}
