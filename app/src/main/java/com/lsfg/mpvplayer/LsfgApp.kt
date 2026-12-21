package com.lsfg.mpvplayer

import android.app.Application
import android.util.Log
import com.lsfg.android.session.NativeBridge
import com.lsfg.mpvplayer.data.SettingsStore
import com.lsfg.mpvplayer.player.MpvConfManager
import com.lsfg.mpvplayer.player.MpvFontConfig
import com.lsfg.mpvplayer.util.DiagLog
import java.io.File

class LsfgApp : Application() {

    val settings: SettingsStore by lazy { SettingsStore(this) }

    override fun onCreate() {
        super.onCreate()
        DiagLog.init(this)
        DiagLog.log("app", "应用启动，上次异常退出=${DiagLog.previousRunCrashed()}")
        // The Vulkan FXFG library has its own ring-buffer log/crash reporter.
        // Without this call its LOGI/W/E output only reaches logcat, which is
        // not available on non-rooted devices when the user exports a report.
        runCatching {
            val logDir = File(filesDir, "logs").apply { mkdirs() }
            NativeBridge.initCrashReporter(
                File(logDir, "native-lsfg-crash.txt").absolutePath,
                File(logDir, "native-lsfg.log").absolutePath,
            )
        }.onFailure {
            DiagLog.log("app", "native FXFG crash reporter 初始化失败: ${it.message}")
        }
        // Seed default macros on first run.
        runCatching { settings.macros() }
        // Publish initial theme state for the Compose tree.
        runCatching {
            com.lsfg.mpvplayer.ui.ThemeState.dynamic.value = settings.dynamicColor()
            com.lsfg.mpvplayer.ui.ThemeState.darkMode.value = settings.darkMode()
        }
        // Make sure an editable mpv.conf exists before the core starts.
        runCatching { MpvConfManager.ensureDefault(this) }
        // libass needs an explicit fontconfig file on Android; otherwise all
        // OSD text (show-text, stats, macro output) renders without glyphs.
        MpvFontConfig.ensure(this)
        // Extract the bundled (open source, GPL/Apache licensed) Anime4K shaders
        // into the mpv config directory so "~~/shaders/..." macros resolve.
        runCatching { extractShaders() }
    }

    private fun extractShaders() {
        val dest = File(filesDir, "mpv/shaders/Anime4K")
        val marker = File(dest, ".v4")
        if (marker.exists()) return
        dest.mkdirs()
        val names = assets.list("shaders/Anime4K") ?: return
        names.forEach { name ->
            runCatching {
                assets.open("shaders/Anime4K/$name").use { input ->
                    File(dest, name).outputStream().use { output -> input.copyTo(output) }
                }
            }.onFailure { Log.w("LsfgApp", "copy shader $name failed", it) }
        }
        marker.writeText("4.0")
    }
}
