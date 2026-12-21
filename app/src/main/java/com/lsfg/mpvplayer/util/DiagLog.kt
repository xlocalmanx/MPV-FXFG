package com.lsfg.mpvplayer.util

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persistent diagnostic log used to capture crashes (including native mpv
 * aborts that never reach the Java uncaught handler) so the user can export the
 * report and share it for analysis.
 */
object DiagLog {
    private const val MAX_FILE_BYTES = 1024L * 1024L
    private const val MAX_FILES = 12
    private const val CLEAN_MARKER = "=== CLEAN_EXIT ==="

    private val lock = Any()
    private var logDir: File? = null
    private var currentFile: File? = null
    private var sessionMarker: File? = null
    private var previousRunCrashed = false
    private var installed = false
    private var cleanMarked = false
    private var truncated = false

    private val timeFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    }
    private val redactKeyValue =
        Regex("(?i)(authorization|cookie|token|password|passwd|secret|sign)\\s*[:=]\\s*\\S+")
    private val redactQuery = Regex("\\?[^\\s\"']+")

    fun init(context: Context) {
        if (logDir != null) return
        val base = File(context.filesDir, "logs").apply { mkdirs() }
        logDir = base

        val marker = File(base, "session.open")
        previousRunCrashed = marker.exists()
        runCatching { marker.writeText(timestamp()) }
        sessionMarker = marker

        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(base, "log-$stamp.txt")
        currentFile = file
        runCatching { file.writeText(header(context)) }
        trimOld(base)
        installUncaughtHandler()
    }

    fun log(tag: String, message: String) {
        val file = currentFile ?: return
        val line = "${timestamp()} [$tag] ${redact(message)}\n"
        synchronized(lock) {
            if (truncated) return
            runCatching {
                if (file.length() > MAX_FILE_BYTES) {
                    truncated = true
                    file.appendText("${timestamp()} [diag] 日志已达大小上限，停止写入本会话\n")
                    return
                }
                file.appendText(line)
            }
        }
    }

    fun log(tag: String, error: Throwable) {
        log(tag, error.stackTraceToString())
    }

    fun markClean() {
        if (cleanMarked) return
        cleanMarked = true
        synchronized(lock) {
            runCatching { sessionMarker?.delete() }
            currentFile?.let { file -> runCatching { file.appendText("\n$CLEAN_MARKER\n") } }
        }
    }

    fun onForeground() {
        cleanMarked = false
        synchronized(lock) {
            runCatching { sessionMarker?.writeText(timestamp()) }
        }
    }

    fun previousRunCrashed(): Boolean = previousRunCrashed

    fun currentPath(): String? = currentFile?.absolutePath

    fun files(): List<File> =
        logDir?.listFiles { f -> f.isFile && f.name.startsWith("log-") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

    fun latest(): File? = files().firstOrNull()

    fun read(file: File): String = runCatching { file.readText() }.getOrDefault("读取日志失败")

    fun exportReport(context: Context): String {
        val sb = StringBuilder()
        sb.append(header(context))
        sb.append("previous_run_unclean=").append(previousRunCrashed).append('\n')
        sb.append("\n--- mpv.conf（已隐藏请求头值）---\n")
        sb.append(redactConf(readMpvConf(context)))
        sb.append("\n--- 日志文件 ---\n")
        val all = files()
        if (all.isEmpty()) {
            sb.append("（无日志）\n")
        } else {
            all.forEach { f ->
                sb.append("\n===== ${f.name} (${f.length()} bytes) =====\n")
                sb.append(read(f))
                if (!sb.endsWith("\n")) sb.append('\n')
            }
        }
        val nativeLog = logDir?.let { File(it, "native-lsfg.log") }
        if (nativeLog != null && nativeLog.isFile) {
            sb.append("\n--- 原生 FXFG 日志（末尾 256 KB）---\n")
            sb.append(readTail(nativeLog, 256 * 1024))
            if (!sb.endsWith("\n")) sb.append('\n')
        }
        val nativeCrash = logDir?.let { File(it, "native-lsfg-crash.txt") }
        if (nativeCrash != null && nativeCrash.isFile) {
            sb.append("\n--- 原生 FXFG 崩溃报告 ---\n")
            sb.append(read(nativeCrash))
            if (!sb.endsWith("\n")) sb.append('\n')
        }
        sb.append("\n--- 自动分析 ---\n")
        sb.append(analyze()).append('\n')
        return sb.toString()
    }

    private fun readTail(file: File, maxBytes: Int): String = runCatching {
        val length = file.length()
        val start = (length - maxBytes).coerceAtLeast(0L)
        java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val bytes = ByteArray((length - start).toInt())
            raf.readFully(bytes)
            String(bytes, Charsets.UTF_8)
        }
    }.getOrDefault("读取原生日志失败")

    /**
     * Smaller payload for ACTION_SEND. Binder transactions are limited to
     * ~1 MB, so the full report (several files) cannot be shared as text.
     */
    fun exportShareReport(context: Context): String {
        val sb = StringBuilder()
        sb.append(header(context))
        sb.append("previous_run_unclean=").append(previousRunCrashed).append('\n')
        val latest = latest()
        if (latest != null) {
            sb.append("\n--- 最新 Kotlin 日志（末尾 256 KB）---\n")
            sb.append(readTail(latest, 256 * 1024))
            if (!sb.endsWith("\n")) sb.append('\n')
        }
        val nativeLog = logDir?.let { File(it, "native-lsfg.log") }
        if (nativeLog != null && nativeLog.isFile) {
            sb.append("\n--- 原生 FXFG 日志（末尾 256 KB）---\n")
            sb.append(readTail(nativeLog, 256 * 1024))
            if (!sb.endsWith("\n")) sb.append('\n')
        }
        sb.append("\n--- 自动分析 ---\n")
        sb.append(analyze()).append('\n')
        return sb.toString()
    }

    fun analyze(): String {
        val nativeLog = logDir?.let { File(it, "native-lsfg.log") }
        val text = files().take(3).joinToString("\n") { read(it) } +
            if (nativeLog != null && nativeLog.isFile) "\n" + readTail(nativeLog, 256 * 1024) else ""
        if (text.isBlank()) return "暂无日志可分析。"
        val findings = ArrayList<String>()
        if (Regex("(?i)sigsegv|sigabrt|abort message|fatal signal|tombstone").containsMatchIn(text)) {
            findings.add("检测到原生崩溃信号（SIGSEGV/SIGABRT 等），通常发生在 libmpv/FFmpeg 渲染或解码阶段。")
        }
        if (text.contains("mpv is not initialized") || text.contains("mpv is not created")) {
            findings.add("libmpv 生命周期错误：内核在未初始化/已销毁时被调用。")
        }
        if (Regex("(?i)context init failed|failed to acquire|egl|opengl|gpu-context").containsMatchIn(text)) {
            findings.add("视频输出/EGL 上下文初始化失败，疑似 vo=gpu / gpu-context=android 不兼容。")
        }
        if (Regex("(?i)mediacodec|hwdec").containsMatchIn(text) &&
            Regex("(?i)error|fail|unsupported").containsMatchIn(text)
        ) {
            findings.add("硬件解码（mediacodec/hwdec）报错，可尝试在 mpv.conf 改为 hwdec=no。")
        }
        if (Regex("(?i)vo=|gpu-next|libplacebo").containsMatchIn(text) &&
            Regex("(?i)error|fail").containsMatchIn(text)
        ) {
            findings.add("渲染器选项报错，可在 mpv.conf 里尝试 vo=gpu 或 vo=gpu-next。")
        }
        if (Regex("(?i)createSwapchain|vkCreateAndroidSurfaceKHR|NATIVE_WINDOW_IN_USE").containsMatchIn(text)) {
            findings.add("FXFG 输出 Surface/交换链创建异常，常见于旋转或 Surface 重建时序竞争。")
        }
        if (Regex("(?i)lsfg resize|Output surface attached").containsMatchIn(text)) {
            findings.add("日志中包含旋转/尺寸重建记录，请结合前后帧率计数判断是否重新初始化成功。")
        }
        if (findings.isEmpty()) findings.add("未匹配到已知错误特征，请把完整报告发给开发者分析。")
        return findings.joinToString("\n")
    }

    fun clearHistory() {
        val current = currentFile
        files().forEach { f -> if (f != current) runCatching { f.delete() } }
    }

    fun statusLine(): String = when {
        previousRunCrashed -> "上次运行可能异常退出"
        else -> "上次运行正常结束"
    }

    private fun installUncaughtHandler() {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                log("crash", "未捕获异常，线程=${thread.name}")
                log("crash", throwable)
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    private fun header(context: Context): String {
        val pkg = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${info.longVersionCode})"
        }.getOrDefault("unknown")
        return buildString {
            append("=== FXFG MPV Player 诊断日志 ===\n")
            append("time=").append(timestamp()).append('\n')
            append("app=").append(pkg).append('\n')
            append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
            append("android=").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
            append("abi=").append(Build.SUPPORTED_ABIS.joinToString(",")).append('\n')
            append("====================\n\n")
        }
    }

    private fun readMpvConf(context: Context): String = runCatching {
        val app = context.applicationContext as Application
        File(app.filesDir, "mpv/mpv.conf").readText()
    }.getOrDefault("")

    private fun redactConf(text: String): String =
        text.lineSequence().joinToString("\n") { line ->
            val l = line.trimStart()
            if (l.startsWith("http-header-fields") || l.startsWith("--http-header-fields")) {
                "http-header-fields=<已隐藏>"
            } else {
                line
            }
        }

    private fun redact(text: String): String {
        if (text.indexOf('=') < 0 && text.indexOf(':') < 0 && text.indexOf('?') < 0) {
            return text
        }
        var out = redactKeyValue.replace(text, "\$1=***")
        out = redactQuery.replace(out, "?<redacted>")
        return out
    }

    private fun trimOld(base: File) {
        val all = base.listFiles { f -> f.isFile && f.name.startsWith("log-") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        all.drop(MAX_FILES).forEach { runCatching { it.delete() } }
    }

    private fun timestamp(): String =
        timeFormat.get()!!.format(Date())
}
