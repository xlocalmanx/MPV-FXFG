package com.lsfg.mpvplayer.player

import android.content.Context
import android.system.Os
import com.lsfg.mpvplayer.util.DiagLog
import java.io.File

/**
 * The fontconfig-enabled libmpv AAR (dev.jdtech.mpv:libmpv 1.0.0+) ships
 * fontconfig, but Android has no /etc/fonts/fonts.conf. Without an explicit
 * config fontconfig cannot create a font provider and every OSD text
 * (show-text, stats, macros) stays invisible.
 *
 * Write a small fonts.conf that points fontconfig at the system font dirs and
 * maps the generic families to fonts shipped by Android/OEMs.
 */
object MpvFontConfig {
    private const val FILE_NAME = "fonts.conf"

    fun ensure(context: Context) {
        val app = context.applicationContext
        val config = File(app.filesDir, FILE_NAME)
        val cache = File(app.cacheDir, "fontconfig").apply { mkdirs() }
        val fonts = File(app.filesDir, "fonts").apply { mkdirs() }
        runCatching {
            config.writeText(buildConfig(cache, fonts))
            Os.setenv("FONTCONFIG_FILE", config.absolutePath, true)
            Os.setenv("FONTCONFIG_PATH", app.filesDir.absolutePath, true)
            DiagLog.log("font", "fonts.conf=${config.absolutePath} cache=${cache.absolutePath}")
        }.onFailure {
            DiagLog.log("font", "fonts.conf 初始化失败: ${it.message}")
        }
    }

    private fun buildConfig(cache: File, fonts: File): String = """
        <fontconfig>
          <dir>/system/fonts/</dir>
          <dir>/product/fonts/</dir>
          <dir>${fonts.absolutePath}</dir>
          <cachedir>${cache.absolutePath}</cachedir>

          <alias>
            <family>sans-serif</family>
            <prefer>
              <family>Noto Sans CJK SC</family>
              <family>Noto Sans CJK TC</family>
              <family>Noto Sans CJK HK</family>
              <family>Noto Sans CJK JP</family>
              <family>Noto Sans CJK KR</family>
              <family>Noto Sans</family>
              <family>MiSans</family>
              <family>Roboto</family>
              <family>Droid Sans</family>
            </prefer>
          </alias>
          <alias>
            <family>serif</family>
            <prefer>
              <family>Noto Serif CJK SC</family>
              <family>Noto Serif CJK TC</family>
              <family>Noto Serif CJK JP</family>
              <family>Noto Serif CJK KR</family>
              <family>Noto Serif</family>
              <family>MiSerif</family>
            </prefer>
          </alias>
          <alias>
            <family>monospace</family>
            <prefer>
              <family>Noto Sans Mono CJK SC</family>
              <family>Noto Sans Mono CJK JP</family>
              <family>Noto Sans Mono CJK KR</family>
              <family>Droid Sans Mono</family>
              <family>MitypeMonoVF</family>
            </prefer>
          </alias>
        </fontconfig>
    """.trimIndent() + "\n"
}
