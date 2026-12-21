package com.lsfg.mpvplayer.player

import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import android.os.PowerManager
import android.provider.MediaStore
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.core.content.ContextCompat
import com.lsfg.mpvplayer.data.AudioTrack
import com.lsfg.mpvplayer.data.CustomMacro
import com.lsfg.mpvplayer.data.FrameGenConfig
import com.lsfg.mpvplayer.data.SubtitleTrack
import com.lsfg.mpvplayer.lsfg.LsfgFramegen
import com.lsfg.mpvplayer.util.DiagLog
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Singleton wrapper around libmpv (via the prebuilt dev.jdtech.mpv:libmpv AAR).
 * Exposes playback state as a StateFlow so Compose can render MD3 controls.
 */
object MpvController {
    private const val TAG = "MpvController"
    private const val THERMAL_MODERATE = 2
    private const val THERMAL_SEVERE = 3

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private var initialized = false
    private var created = false
    private var appContext: Context? = null
    private var mpv: MPVLib? = null
    private val mpvCore: MPVLib
        get() = requireNotNull(mpv) { "libmpv core is not created" }
    private var pendingSubtitles: List<SubtitleTrack> = emptyList()
    private val observed = HashSet<String>()

    @Volatile
    private var surfaceAttached = false
    private var mpvSurface: Surface? = null
    private var lastSurfaceWidth = 0
    private var lastSurfaceHeight = 0
    private var currentSurface: Surface? = null
    private var displaySurface: Surface? = null
    private var displayWidth = 0
    private var displayHeight = 0
    private var lastSurfaceFrameRate = -1.0
    private var effectiveVo = "gpu"
    private var appliedVo = ""
    private var fgEnabled = false
    private var fgMultiplier = 2
    private var fgFillDisplay = true
    private var fgHalfFlow = true
    private var fgPerformance = false
    private var fgWideMotion = false
    private var fgGpuTiming = false
    private var fgConfig = FrameGenConfig()
    private var deviceRefreshRate = 0.0
    private var lastSmoothingKey = ""
    private var smoothingSuspended = false
    private var thermalStatus = 0
    private var powerSaveMode = false
    private var thermalMonitorStarted = false
    private var thermalReceiver: BroadcastReceiver? = null
    private var thermalListener: Any? = null

    private var captureReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var lsfgExecutor: ExecutorService? = null
    @Volatile private var lsfgActive = false
    @Volatile private var lsfgStarting = false
    @Volatile private var lsfgToken = 0
    private var lsfgWidth = 0
    private var lsfgHeight = 0
    private var lsfgMultiplier = 0
    private var lsfgAttemptKey = ""
    @Volatile private var videoLoaded = false
    @Volatile private var pendingLsfgCommit: (() -> Unit)? = null
    private var pendingStartPosition = 0.0
    private var lastStats: LsfgFramegen.Stats? = null
    private var lastStatsAt = 0L
    @Volatile private var statsRunning = false
    private var statsLogTicks = 0
    private var lsfgRestartRunnable: Runnable? = null
    private val lsfgNativeLock = Any()

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val restoreSmoothing = Runnable {
        if (initialized && fgEnabled && !_state.value.paused) {
            smoothingSuspended = false
            applySmoothing(true, force = true)
        }
    }

    private val containerFpsCheck = Runnable {
        if (initialized && fgEnabled) applyFrameGenOutput(force = false)
    }

    private val statsTick = object : Runnable {
        override fun run() {
            if (!statsRunning || !lsfgActive) return
            val now = SystemClock.elapsedRealtime()
            val snap = LsfgFramegen.stats()
            if (snap != null) {
                val prev = lastStats
                val prevAt = lastStatsAt
                lastStats = snap
                lastStatsAt = now
                if (prev != null && now > prevAt) {
                    val seconds = (now - prevAt) / 1000.0
                    val posted = (snap.posted - prev.posted).coerceAtLeast(0L)
                    val generated = (snap.generated - prev.generated).coerceAtLeast(0L)
                    val input = (posted - generated).coerceAtLeast(0L)
                    _state.update {
                        it.copy(
                            lsfgActive = true,
                            lsfgStarting = false,
                            lsfgMultiplier = lsfgMultiplier,
                            lsfgInputFps = input / seconds,
                            lsfgGeneratedFps = generated / seconds,
                            lsfgOutputFps = posted / seconds,
                            lsfgLatencyMs = snap.latencyMs,
                            lsfgFlowMs = snap.flowMs,
                            lsfgFusionMs = snap.fusionMs,
                        )
                    }
                    statsLogTicks++
                    if (statsLogTicks % 5 == 0) {
                        DiagLog.log(
                            "lsfg-stats",
                            "display=${displayWidth}x$displayHeight " +
                                "capture=${lsfgWidth}x$lsfgHeight " +
                                "mult=${lsfgMultiplier}x generated=${snap.generated} " +
                                "posted=${snap.posted} unique=${snap.unique} " +
                                "latency=${"%.1f".format(snap.latencyMs)}ms " +
                                "queue=${"%.1f".format(snap.queueMs)}ms " +
                                "flow=${"%.2f".format(snap.flowMs)}ms " +
                                "fusion=${"%.2f".format(snap.fusionMs)}ms",
                        )
                        DiagLog.log("lsfg-diag", LsfgFramegen.swapchainDiag())
                    }
                }
            }
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val logObserver = object : MPVLib.LogObserver {
        override fun logMessage(prefix: String, level: Int, text: String) {
            if (level <= MPVLib.MpvLogLevel.MPV_LOG_LEVEL_INFO) {
                val tag = if (level <= MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR) "mpv/error" else "mpv/info"
                DiagLog.log(tag, "$prefix: $text")
            }
            if (level <= MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR) Log.e(TAG, "$prefix: $text")
        }
    }

    private val observer = object : MPVLib.EventObserver {
        override fun eventProperty(property: String) {}
        override fun eventProperty(property: String, value: Long) = onProp(property, value)
        override fun eventProperty(property: String, value: Double) = onProp(property, value)
        override fun eventProperty(property: String, value: Boolean) = onProp(property, value)
        override fun eventProperty(property: String, value: String) = onProp(property, value)
        override fun event(eventId: Int) = onEvent(eventId)
        override fun eventEndFile(reason: Int, error: Int) = onEndFile(reason, error)
    }

    fun ensureInit(context: Context): Boolean {
        if (initialized) return true
        val app = context.applicationContext
        appContext = app
        ensureThermalMonitor(app)
        DiagLog.log("init", "开始初始化 libmpv, fxfg=${LsfgFramegen.isAvailable}")
        var justCreated = false
        val result = runCatching {
            // User editable config (loaded by libmpv because config=yes).
            MpvConfManager.ensureDefault(app)
            val conf = MpvConfManager.read(app)
            val mpvDir = File(app.filesDir, "mpv").apply { mkdirs() }

            MpvFontConfig.ensure(app)
            mpv = MPVLib.create(app)
            justCreated = true
            opt("sub-fonts-dir", File(app.filesDir, "fonts").apply { mkdirs() }.absolutePath)
            created = true
            opt("config-dir", mpvDir.absolutePath)
            opt("config", "yes")
            // Only provide safety fallbacks when the user config omits a key,
            // so mpv.conf stays authoritative.
            fun fallback(key: String, value: String) {
                if (!MpvConfManager.mentions(conf, key)) opt(key, value)
            }
            fallback("vo", "gpu")
            fallback("gpu-context", "android")
            fallback("hwdec", "mediacodec")
            fallback("interpolation", "no")
            fallback("video-sync", "audio")
            fallback("tscale", "oversample")
            fallback("keep-open", "yes")
            fallback("idle", "yes")
            // Never let mpv open a window before the Android Surface is attached.
            opt("force-window", "no")
            fallback("keepaspect", "yes")
            fallback("panscan", "0")
            fallback("osc", "no")
            fallback("osd-level", "1")
            fallback("input-default-bindings", "no")
            fallback("input-vo-keyboard", "no")
            fallback("sub-auto", "no")
            fallback("audio-file-auto", "no")
            fallback("cache", "yes")
            fallback("ytdl", "no")
            opt("screenshot-format", "png")
            opt("screenshot-directory", File(app.filesDir, "screenshots").apply { mkdirs() }.absolutePath)
            mpvCore.init()
            mpvCore.addObserver(observer)
            mpvCore.addLogObserver(logObserver)

            observe("time-pos", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            observe("duration", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            observe("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
            observe("speed", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            observe("volume", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            observe("media-title", MPVLib.MpvFormat.MPV_FORMAT_STRING)
            observe("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
            observe("container-fps", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            observe("estimated-vf-fps", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            observe("display-fps", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            observe("estimated-display-fps", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            observe("decoder-frame-drop-count", MPVLib.MpvFormat.MPV_FORMAT_INT64)
            observe("frame-drop-count", MPVLib.MpvFormat.MPV_FORMAT_INT64)
            observe("mistimed-frame-count", MPVLib.MpvFormat.MPV_FORMAT_INT64)
            observe("sid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
            observe("aid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
            observe("sub-delay", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            observe("sub-font-size", MPVLib.MpvFormat.MPV_FORMAT_INT64)
            observe("glsl-shaders", MPVLib.MpvFormat.MPV_FORMAT_STRING)
            observe("video-params/w", MPVLib.MpvFormat.MPV_FORMAT_INT64)
            observe("video-params/h", MPVLib.MpvFormat.MPV_FORMAT_INT64)
            observe("video-params/rotate", MPVLib.MpvFormat.MPV_FORMAT_INT64)
            logEffectiveOptions()
            initialized = true
        }
        result.onFailure {
            Log.e(TAG, "init failed", it)
            DiagLog.log("init", "libmpv 初始化失败")
            DiagLog.log("init", it)
        }
        if (!initialized && justCreated) {
            runCatching { mpvCore.destroy() }
            mpv = null
            created = false
        }
        DiagLog.log("init", if (initialized) "libmpv 初始化完成" else "libmpv 不可用")
        return initialized
    }

    private fun logEffectiveOptions() {
        val names = listOf(
            "config", "config-dir", "vo", "gpu-context", "hwdec",
            "force-window", "wid", "idle", "keep-open", "msg-level",
        )
        names.forEach { name ->
            val value = runCatching { mpvCore.getPropertyString(name) }.getOrNull()
            DiagLog.log("opt", "$name=$value")
            if (name == "vo" && !value.isNullOrBlank() && value != "null") effectiveVo = value
        }
    }

    private fun opt(key: String, value: String) {
        runCatching { mpvCore.setOptionString(key, value) }
    }

    private fun observe(name: String, format: Int) {
        if (observed.add(name)) runCatching { mpvCore.observeProperty(name, format) }
    }

    /**
     * Binds the visible player SurfaceView. With framegen enabled this does
     * not feed mpv directly: an ImageReader receives mpv's GPU output and the
     * native FXFG render loop blits generated frames to this display surface.
     * If framegen is off or unavailable we fall back to the original direct
     * mpv Surface path.
     */
    fun attachDisplaySurface(surface: Surface, width: Int, height: Int) {
        if (!initialized) {
            DiagLog.log("surface", "跳过 attachDisplaySurface：libmpv 未初始化")
            return
        }
        val surfaceChanged = displaySurface !== surface
        DiagLog.log(
            "surface",
            "attachDisplaySurface valid=${surface.isValid} ${width}x$height " +
                "new=${surfaceChanged} hash=${System.identityHashCode(surface)}",
        )
        displaySurface = surface
        currentSurface = surface
        lastSurfaceFrameRate = -1.0
        deviceRefreshRate = readRefreshRate()
        // The same Surface is reused across rotations; only its geometry
        // changes. Let updateSurfaceSize() decide whether FXFG really needs a
        // restart, so duplicate surfaceChanged callbacks cannot reset the
        // output to a stale aspect ratio.
        if (surfaceAttached && !surfaceChanged) {
            updateSurfaceSize(width, height)
            return
        }
        val (orientedW, orientedH) = normalizeOrientation(width, height)
        displayWidth = max(orientedW, 1)
        displayHeight = max(orientedH, 1)
        // A new Surface object must never reuse the previous FXFG output
        // binding: the old ANativeWindow may already be detached, which shows
        // up as a frozen/black picture after an orientation change.
        if (surfaceChanged) lsfgAttemptKey = ""
        applyFrameGenOutput(force = true)
    }

    /**
     * libmpv's android gpu-context keeps its own swapchain size. Without
     * updating `android-surface-size` after rotation, the EGL surface keeps the
     * old (e.g. portrait) width/stride while the window is landscape, which
     * shows up as the picture being split into scrambled tiles.
     *
     * With framegen active the visible Surface belongs to FXFG, so mpv's
     * capture surface and the FXFG output swapchain have to be rebuilt for the
     * new geometry instead of only poking the property.
     */
    fun updateSurfaceSize(width: Int, height: Int) {
        if (!initialized) return
        if (width <= 0 || height <= 0) return
        // SurfaceHolder.surfaceChanged can deliver the previous rotation's
        // portrait geometry after the Activity is already landscape. Trust the
        // current configuration orientation and transpose stale dimensions so
        // a portrait capture is never committed to a landscape swapchain.
        val (orientedW, orientedH) = normalizeOrientation(width, height)
        if (orientedW != width || orientedH != height) {
            DiagLog.log(
                "surface",
                "transpose stale geometry ${width}x$height -> ${orientedW}x$orientedH",
            )
        }
        val sizeChanged = orientedW != displayWidth || orientedH != displayHeight
        displayWidth = orientedW
        displayHeight = orientedH
        if (lsfgActive || lsfgStarting) {
            // A delayed orientation callback often arrives after
            // surfaceChanged already restarted FXFG at the same size.
            // Restarting again would cancel the in-flight native init and
            // leave the output frozen/black, so ignore the duplicate.
            if (!sizeChanged) {
                DiagLog.log("surface", "skip duplicate FXFG resize (same size)")
                return
            }
            DiagLog.log("surface", "lsfg resize display=${width}x$height")
            deviceRefreshRate = readRefreshRate()
            lastSurfaceFrameRate = -1.0
            applySurfaceFrameRate(if (fgEnabled) deviceRefreshRate else 0.0)
            // Let the SurfaceView settle before stopping FXFG and switching
            // mpv's VO. Restarting inside surfaceChanged rotated the display
            // Surface while mpv was recreating its EGL surface, which failed
            // with "Could not create EGL surface!" and left video black.
            scheduleLsfgRestart()
            return
        }
        if (!surfaceAttached) return
        if (width == lastSurfaceWidth && height == lastSurfaceHeight) return
        lastSurfaceWidth = width
        lastSurfaceHeight = height
        DiagLog.log("surface", "size=${width}x$height")
        runCatching { mpvCore.setPropertyString("android-surface-size", "${width}x$height") }
            .onFailure { DiagLog.log("surface", "设置 android-surface-size 失败: ${it.message}") }
    }

    private fun normalizeOrientation(width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || width == height) return width to height
        val orientation = appContext?.resources?.configuration?.orientation ?: return width to height
        val wantsLandscape = width > height
        return when (orientation) {
            Configuration.ORIENTATION_LANDSCAPE ->
                if (!wantsLandscape) height to width else width to height
            Configuration.ORIENTATION_PORTRAIT ->
                if (wantsLandscape) height to width else width to height
            else -> width to height
        }
    }

    private fun scheduleLsfgRestart(delayMs: Long = 350L) {
        lsfgRestartRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            lsfgRestartRunnable = null
            if (initialized && fgEnabled) {
                DiagLog.log("surface", "surface settled — restart FXFG")
                applyFrameGenOutput(force = true)
            }
        }
        lsfgRestartRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelScheduledLsfgRestart() {
        lsfgRestartRunnable?.let { mainHandler.removeCallbacks(it) }
        lsfgRestartRunnable = null
    }

    fun detachSurface() {
        lsfgToken++
        pendingLsfgCommit = null
        stopLsfgInternal()
        surfaceAttached = false
        mpvSurface = null
        appliedVo = ""
        currentSurface = null
        displaySurface = null
        displayWidth = 0
        displayHeight = 0
        lastSurfaceFrameRate = -1.0
        lastSurfaceWidth = 0
        lastSurfaceHeight = 0
        lsfgExecutor?.shutdownNow()
        lsfgExecutor = null
        if (!initialized) return
        // Uninit the video output before releasing the Surface so mpv never
        // touches a dead ANativeWindow (also mirrors mpv-android's lifecycle).
        runCatching { mpvCore.setPropertyString("vo", "null") }
        runCatching { mpvCore.setPropertyString("force-window", "no") }
        runCatching { mpvCore.detachSurface() }
        _state.update {
            it.copy(
                lsfgActive = false,
                lsfgStarting = false,
                lsfgAutoPassthrough = false,
                lsfgMultiplier = 0,
                lsfgInputFps = 0.0,
                lsfgGeneratedFps = 0.0,
                lsfgOutputFps = 0.0,
            )
        }
    }

    private fun attachMpvTo(surface: Surface, width: Int, height: Int) {
        val changed = mpvSurface !== surface
        // attachSurface() only updates mpv's `wid` option. It does not
        // recreate an already-running gpu VO, so switching directly from the
        // visible SurfaceView to the capture ImageReader leaves mpv drawing
        // into the display while FXFG also blits into it (the large/small
        // duplicate image). Force a VO reinit by alternating the VO list name.
        // Keep gpu first in both variants: gpu-next/libplacebo changed the
        // captured frame on this device (portrait-stretched picture as soon
        // as framegen took over), while the original app only uses gpu.
        // Do not use vo=null here: that makes mpv insert the missing lavfi
        // rotate filter while it reconfigures, which loses 90° rotation.
        runCatching { mpvCore.attachSurface(surface) }
            .onSuccess {
                surfaceAttached = true
                mpvSurface = surface
                lastSurfaceWidth = width
                lastSurfaceHeight = height
                runCatching { mpvCore.setPropertyString("android-surface-size", "${width}x$height") }
                if (changed || appliedVo.isBlank()) {
                    val nextVo = if (changed && appliedVo.isNotBlank()) {
                        if (appliedVo == "gpu,lavfi") "gpu" else "gpu,lavfi"
                    } else {
                        "gpu"
                    }
                    runCatching { mpvCore.setPropertyString("vo", nextVo) }
                    appliedVo = nextVo
                    DiagLog.log("surface", "mpv VO switch -> $nextVo")
                }
                runCatching { mpvCore.setPropertyString("force-window", "yes") }
            }
            .onFailure {
                surfaceAttached = false
                mpvSurface = null
                DiagLog.log("surface", "attachSurface 失败: ${it.message}")
            }
    }

    private fun attachDirect() {
        val surface = displaySurface ?: return
        attachMpvTo(surface, max(displayWidth, 1), max(displayHeight, 1))
    }

    private fun detachMpvOutput() {
        if (!initialized) return
        runCatching { mpvCore.setPropertyString("vo", "null") }
        runCatching { mpvCore.setPropertyString("force-window", "no") }
        runCatching { mpvCore.detachSurface() }
        surfaceAttached = false
        mpvSurface = null
        appliedVo = ""
        lastSurfaceWidth = 0
        lastSurfaceHeight = 0
    }

    private fun executor(): ExecutorService {
        val current = lsfgExecutor
        if (current != null && !current.isShutdown) return current
        return Executors.newSingleThreadExecutor { r ->
            Thread(r, "lsfg-init").apply { isDaemon = true }
        }.also { lsfgExecutor = it }
    }

    private fun captureSize(): Pair<Int, Int> {
        val (orientedW, orientedH) = normalizeOrientation(displayWidth, displayHeight)
        var w = max(orientedW, 2)
        var h = max(orientedH, 2)
        val longEdge = max(w, h)
        if (longEdge > 1920) {
            val scale = 1920f / longEdge
            w = (w * scale).roundToInt().coerceAtLeast(2)
            h = (h * scale).roundToInt().coerceAtLeast(2)
        }
        if (w % 2 != 0) w--
        if (h % 2 != 0) h--
        return w to h
    }

    private fun ensureThermalMonitor(ctx: Context) {
        if (thermalMonitorStarted) return
        thermalMonitorStarted = true
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        powerSaveMode = runCatching { pm.isPowerSaveMode }.getOrDefault(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            thermalStatus = runCatching { pm.currentThermalStatus }.getOrDefault(0)
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                if (status == thermalStatus) return@OnThermalStatusChangedListener
                thermalStatus = status
                DiagLog.log("thermal", "status=$status")
                mainHandler.post {
                    if (fgEnabled) applyFrameGenOutput(force = false)
                }
            }
            runCatching { pm.addThermalStatusListener(listener) }
                .onSuccess { thermalListener = listener }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val current = appContext
                    ?.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val now = runCatching { current?.isPowerSaveMode ?: false }.getOrDefault(false)
                if (now == powerSaveMode) return
                powerSaveMode = now
                DiagLog.log("thermal", "powersave=$now")
                mainHandler.post {
                    if (fgEnabled) applyFrameGenOutput(force = false)
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                ctx,
                receiver,
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.onSuccess { thermalReceiver = receiver }
    }

    private fun refreshThermalState() {
        val ctx = appContext ?: return
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        powerSaveMode = runCatching { pm.isPowerSaveMode }.getOrDefault(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            thermalStatus = runCatching { pm.currentThermalStatus }.getOrDefault(thermalStatus)
        }
    }

    private fun activeFgConfig(): FrameGenConfig {
        val thermalDown = thermalStatus >= THERMAL_MODERATE
        val multiplierDown = thermalStatus >= THERMAL_SEVERE || powerSaveMode
        if (!thermalDown && !powerSaveMode) return fgConfig
        var cfg = fgConfig
        if (thermalDown || powerSaveMode) {
            cfg = cfg.copy(
                performanceMode = true,
                halfFlow = true,
                wideMotion = false,
            )
        }
        if (multiplierDown) {
            cfg = cfg.copy(multiplier = cfg.multiplier.coerceAtMost(2))
        }
        return cfg
    }

    private fun effectiveMultiplier(): Int {
        val cap = activeFgConfig().multiplier.coerceIn(2, 6)
        if (!fgFillDisplay) return cap
        val base = _state.value.containerFps
        val refresh = if (deviceRefreshRate > 1.0) deviceRefreshRate else _state.value.displayFps
        if (base > 1.0 && refresh > 1.0) {
            // Pick the largest integer multiplier whose output stays within the
            // panel refresh rate. 60fps on a 90Hz panel must not generate 120fps
            // just to be dropped again; when no multiplier fits, pass through.
            val maxAllowed = refresh * 1.02
            for (m in 6 downTo 2) {
                if (base * m <= maxAllowed) return minOf(m, cap)
            }
            return 0
        }
        return cap
    }

    private fun framegenKey(multiplier: Int, captureW: Int, captureH: Int): String =
        "$multiplier|${activeFgConfig().hashCode()}|$fgFillDisplay|" +
            "${displayWidth}x$displayHeight|${captureW}x$captureH"

    /** Native bypass must be active while paused, seeking or playing at != 1x. */
    private fun applyRuntimeBypass() {
        if (!fgEnabled) return
        val suspended = smoothingSuspended ||
            _state.value.paused ||
            abs(_state.value.speed - 1.0) > 0.01
        LsfgFramegen.setBypass(fgConfig.bypass || suspended)
    }

    private fun applyFrameGenOutput(force: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { applyFrameGenOutput(force) }
            return
        }
        val ctx = appContext ?: return
        if (displaySurface == null) return
        if (!fgEnabled) {
            lsfgAttemptKey = ""
            stopLsfgInternal(detachMpv = false)
            attachDirect()
            cleanupCapture()
            applySmoothing(false, force = true)
            _state.update {
                it.copy(
                    lsfgActive = false,
                    lsfgStarting = false,
                    lsfgAutoPassthrough = false,
                    lsfgMultiplier = 0,
                    lsfgError = null,
                )
            }
            return
        }
        if (!LsfgFramegen.isAvailable || Build.VERSION.SDK_INT < 28) {
            lsfgAttemptKey = ""
            stopLsfgInternal(detachMpv = false)
            attachDirect()
            cleanupCapture()
            applySmoothing(false, force = true)
            val reason = when {
                !LsfgFramegen.isAvailable -> "FXFG 原生库未加载"
                Build.VERSION.SDK_INT < 28 -> "系统版本过低，无法读取 HardwareBuffer"
                else -> "FXFG 原生库不可用或未就绪"
            }
            _state.update {
                it.copy(
                    lsfgActive = false,
                    lsfgStarting = false,
                    lsfgAutoPassthrough = false,
                    lsfgMultiplier = 0,
                    lsfgError = reason,
                )
            }
            return
        }
        if (_state.value.videoWidth <= 0 || _state.value.videoHeight <= 0) {
            // Audio-only or dimensions not known yet: stay on the direct path
            // until video params arrive, then applyFrameGenOutput() is retried.
            lsfgAttemptKey = ""
            stopLsfgInternal(detachMpv = false)
            attachDirect()
            cleanupCapture()
            applySmoothing(false, force = true)
            _state.update {
                it.copy(
                    lsfgActive = false,
                    lsfgStarting = false,
                    lsfgAutoPassthrough = false,
                    lsfgMultiplier = 0,
                    lsfgError = null,
                )
            }
            return
        }
        val multiplier = effectiveMultiplier()
        if (multiplier < 2) {
            // Auto mode: the source already matches the panel refresh rate,
            // interpolation would only waste GPU time and add latency.
            lsfgAttemptKey = "passthrough|${activeFgConfig().hashCode()}|$fgFillDisplay|" +
                "${displayWidth}x$displayHeight"
            stopLsfgInternal(detachMpv = false)
            attachDirect()
            cleanupCapture()
            applySmoothing(false, force = true)
            _state.update {
                it.copy(
                    lsfgActive = false,
                    lsfgStarting = false,
                    lsfgAutoPassthrough = true,
                    lsfgMultiplier = 0,
                    lsfgError = null,
                )
            }
            return
        }
        val (captureW, captureH) = captureSize()
        val key = framegenKey(multiplier, captureW, captureH)
        val running = lsfgActive || lsfgStarting
        if (key == lsfgAttemptKey && (!force || running)) return
        lsfgAttemptKey = key
        startLsfg(multiplier, captureW, captureH)
    }

    private fun startLsfg(multiplier: Int, captureW: Int, captureH: Int) {
        val ctx = appContext ?: return
        // Keep mpv on a real GPU output while the offscreen reader is rebuilt.
        // If we leave it on vo=null, mpv cannot apply the container rotation
        // (its lavfi rotate filter is not in this libmpv build), and the
        // video stays sideways even after the gpu VO is reattached.
        stopLsfgInternal(detachMpv = false)
        attachDirect()
        cleanupCapture()
        val token = ++lsfgToken
        val activeConfig = activeFgConfig()
        lsfgStarting = true
        lsfgActive = false
        lsfgMultiplier = multiplier
        lastStats = null
        lastStatsAt = 0L
        DiagLog.log(
            "lsfg",
            "start display=${displayWidth}x$displayHeight " +
                "capture=${captureW}x$captureH mult=${multiplier}x " +
                "flow=${if (activeConfig.halfFlow) "half" else "full"} " +
                "perf=${activeConfig.performanceMode} wide=${activeConfig.wideMotion} " +
                "timing=$fgGpuTiming refresh=$deviceRefreshRate " +
                "thermal=$thermalStatus powersave=$powerSaveMode",
        )
        _state.update {
            it.copy(
                lsfgActive = false,
                lsfgStarting = true,
                lsfgAutoPassthrough = false,
                lsfgMultiplier = multiplier,
                lsfgInputFps = 0.0,
                lsfgGeneratedFps = 0.0,
                lsfgOutputFps = 0.0,
                lsfgError = null,
            )
        }
        val periodNs = if (deviceRefreshRate > 1.0) {
            (1_000_000_000.0 / deviceRefreshRate).roundToLong()
        } else {
            0L
        }
        executor().execute {
            val thread = HandlerThread("lsfg-capture").apply { start() }
            val reader = try {
                ImageReader.newInstance(
                    captureW,
                    captureH,
                    PixelFormat.RGBA_8888,
                    5,
                    HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or
                        HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or
                        HardwareBuffer.USAGE_CPU_READ_OFTEN,
                ).also { r ->
                    r.setOnImageAvailableListener(
                        { source ->
                            val image = runCatching { source.acquireLatestImage() }.getOrNull()
                            if (image != null) {
                                try {
                                    val buffer = image.hardwareBuffer
                                    if (buffer != null) {
                                        val ts = if (image.timestamp > 0L) {
                                            image.timestamp
                                        } else {
                                            System.nanoTime()
                                        }
                                        LsfgFramegen.pushFrame(buffer, ts)
                                    }
                                } catch (_: Throwable) {
                                } finally {
                                    image.close()
                                }
                            }
                        },
                        Handler(thread.looper),
                    )
                }
            } catch (t: Throwable) {
                thread.quitSafely()
                mainHandler.post { lsfgInitFailed(token, "创建捕获 Surface 失败: ${t.message}") }
                return@execute
            }
            if (token != lsfgToken) {
                reader.close()
                thread.quitSafely()
                return@execute
            }
            captureReader = reader
            captureThread = thread
            // Native init/destroy must be strictly serialized. A rotation
            // can request a restart while the previous init is still running;
            // destroying that context underneath it leaves the output
            // surface frozen or black until the app is restarted.
            val rc = synchronized(lsfgNativeLock) {
                LsfgFramegen.init(
                    ctx,
                    captureW,
                    captureH,
                    multiplier,
                    activeConfig,
                    periodNs,
                )
            }
            if (token != lsfgToken) {
                synchronized(lsfgNativeLock) {
                    cleanupCapture()
                    LsfgFramegen.destroy()
                }
                return@execute
            }
            if (rc != LsfgFramegen.OK) {
                synchronized(lsfgNativeLock) {
                    cleanupCapture()
                    LsfgFramegen.destroy()
                }
                mainHandler.post { lsfgInitFailed(token, "FXFG 初始化失败 code=$rc") }
                return@execute
            }
            mainHandler.post {
                if (token != lsfgToken) {
                    synchronized(lsfgNativeLock) {
                        cleanupCapture()
                        LsfgFramegen.destroy()
                    }
                    return@post
                }
                val display = displaySurface
                if (display == null) {
                    synchronized(lsfgNativeLock) {
                        cleanupCapture()
                        LsfgFramegen.destroy()
                    }
                    return@post
                }
                val commit = {
                    commitLsfgOutput(
                        token,
                        display,
                        reader,
                        captureW,
                        captureH,
                        multiplier,
                        periodNs,
                    )
                }
                if (videoLoaded) {
                    pendingLsfgCommit = null
                    commit()
                } else {
                    // mpv must stay on the visible gpu VO until the file is
                    // loaded, otherwise its missing lavfi rotate filter leaves
                    // the video sideways. The output switch is committed from
                    // FILE_LOADED once rotation has been applied.
                    pendingLsfgCommit = commit
                    DiagLog.log("lsfg", "等待 FILE_LOADED 后切换输出")
                }
            }
        }
    }

    private fun commitLsfgOutput(
        token: Int,
        display: Surface,
        reader: ImageReader,
        captureW: Int,
        captureH: Int,
        multiplier: Int,
        periodNs: Long,
    ) {
        if (token != lsfgToken) return
        // A rotation/flip can land between FXFG init and this commit. The
        // capture reader was sized for the old geometry, so committing it
        // would feed a portrait frame into a landscape swapchain (the picture
        // becomes stretched about a second after rotating). Rebuild instead.
        val (expectedW, expectedH) = captureSize()
        if (display !== displaySurface || captureW != expectedW || captureH != expectedH) {
            DiagLog.log(
                "lsfg",
                "丢弃过期捕获 ${captureW}x$captureH，当前 ${expectedW}x$expectedH " +
                    "surface=${if (display === displaySurface) "same" else "changed"}",
            )
            lsfgActive = false
            lsfgStarting = false
            lsfgAttemptKey = ""
            synchronized(lsfgNativeLock) {
                cleanupCapture()
                LsfgFramegen.destroy()
            }
            scheduleLsfgRestart()
            return
        }
        // Switch mpv to the capture Surface first. attachMpvTo() alternates the
        // VO list, which makes mpv reinitialize the running VO on the new
        // `wid` and releases the visible SurfaceView producer without going
        // through vo=null (which would break 90° autorotation).
        attachMpvTo(reader.surface, captureW, captureH)
        if (token != lsfgToken) return
        synchronized(lsfgNativeLock) {
            if (token != lsfgToken) {
                cleanupCapture()
                LsfgFramegen.destroy()
                return
            }
            LsfgFramegen.setOutputSurface(display, displayWidth, displayHeight)
            LsfgFramegen.setVsyncPeriodNs(periodNs)
        }
        DiagLog.log("lsfg-diag", LsfgFramegen.swapchainDiag())
        mainHandler.postDelayed({
            if (lsfgActive && token == lsfgToken) logMpvGeometry("capture")
        }, 450L)
        lsfgWidth = captureW
        lsfgHeight = captureH
        lsfgActive = true
        lsfgStarting = false
        applySmoothing(true, force = true)
        applyRuntimeBypass()
        startStats()
        _state.update {
            it.copy(
                lsfgActive = true,
                lsfgStarting = false,
                lsfgAutoPassthrough = false,
                lsfgMultiplier = multiplier,
                lsfgError = null,
            )
        }
        val activeConfig = activeFgConfig()
        DiagLog.log(
            "lsfg",
            "active capture=${captureW}x$captureH mult=${multiplier}x " +
                "flow=${if (activeConfig.halfFlow) "half" else "full"} " +
                "perf=${activeConfig.performanceMode} wide=${activeConfig.wideMotion} " +
                "timing=$fgGpuTiming thermal=$thermalStatus powersave=$powerSaveMode",
        )
    }

    private fun lsfgInitFailed(token: Int, message: String) {
        if (token != lsfgToken) return
        lsfgActive = false
        lsfgStarting = false
        lsfgMultiplier = 0
        lsfgAttemptKey = ""
        synchronized(lsfgNativeLock) {
            cleanupCapture()
            LsfgFramegen.destroy()
        }
        attachDirect()
        applySmoothing(false, force = true)
        _state.update {
            it.copy(
                lsfgActive = false,
                lsfgStarting = false,
                lsfgAutoPassthrough = false,
                lsfgMultiplier = 0,
                lsfgInputFps = 0.0,
                lsfgGeneratedFps = 0.0,
                lsfgOutputFps = 0.0,
                lsfgError = null,
                subtitles = emptyList(),
                audios = emptyList(),
                activeSubId = "",
                activeAudioId = "",
            )
        }
        DiagLog.log("lsfg", message)
    }

    private fun logMpvGeometry(stage: String) {
        val props = listOf(
            "vo", "wid", "android-surface-size", "keepaspect", "panscan",
            "video-zoom", "video-params/w", "video-params/h", "video-params/par",
            "video-params/aspect", "width", "height", "dwidth", "dheight",
            "osd-dimensions/w", "osd-dimensions/h", "osd-dimensions/aspect",
        )
        val summary = props.joinToString(" ") { name ->
            val v = runCatching { mpvCore.getPropertyString(name) }.getOrNull() ?: "null"
            "$name=$v"
        }
        DiagLog.log(
            "mpv-geom",
            "$stage display=${displayWidth}x$displayHeight capture=${lsfgWidth}x$lsfgHeight $summary",
        )
    }

    private fun cleanupCapture() {
        captureReader?.setOnImageAvailableListener(null, null)
        captureReader?.close()
        captureReader = null
        captureThread?.quitSafely()
        captureThread = null
        lsfgWidth = 0
        lsfgHeight = 0
    }

    private fun stopLsfgInternal(detachMpv: Boolean = true) {
        cancelScheduledLsfgRestart()
        lsfgToken++
        pendingLsfgCommit = null
        statsRunning = false
        statsLogTicks = 0
        mainHandler.removeCallbacks(statsTick)
        lsfgActive = false
        lsfgStarting = false
        lsfgMultiplier = 0
        lastStats = null
        lastStatsAt = 0L
        if (detachMpv) detachMpvOutput()
        synchronized(lsfgNativeLock) {
            // Keep capture teardown and native destroy atomic with respect to
            // an in-flight init; otherwise rotating quickly can close the
            // ImageReader while init is still using its Surface.
            if (detachMpv) {
                cleanupCapture()
            } else {
                // mpv is still rendering into this reader's Surface. Leave
                // the reader open until the caller has reattached mpv to the
                // visible Surface, then cleanupCapture() closes it.
                captureReader?.setOnImageAvailableListener(null, null)
                captureThread?.quitSafely()
                captureThread = null
            }
            // Join the native worker before releasing the output window.
            // destroy() stops and joins the render thread while the
            // ANativeWindow is still owned by the render loop; then
            // setOutputSurface(null) can release it safely. The old order
            // released the window first, which let the worker write into a
            // detached buffer during a rotation restart (SIGSEGV in the CPU
            // blit, and a permanently broken SurfaceView afterwards).
            LsfgFramegen.destroy()
            LsfgFramegen.setOutputSurface(null, 0, 0)
        }
    }

    private fun startStats() {
        statsRunning = true
        statsLogTicks = 0
        lastStats = LsfgFramegen.stats()
        lastStatsAt = SystemClock.elapsedRealtime()
        mainHandler.removeCallbacks(statsTick)
        mainHandler.postDelayed(statsTick, 1000L)
    }

    fun load(
        title: String,
        url: String,
        headers: Map<String, String>,
        subtitles: List<SubtitleTrack>,
        startPosition: Double = 0.0,
    ) {
        if (!initialized) {
            DiagLog.log("load", "拒绝播放：libmpv 未初始化")
            _state.update { it.copy(error = "播放器内核初始化失败，请在 设置 → 诊断与崩溃日志 导出日志") }
            return
        }
        pendingSubtitles = subtitles
        videoLoaded = false
        pendingLsfgCommit = null
        pendingStartPosition = startPosition.coerceAtLeast(0.0)
        DiagLog.log(
            "load",
            "title=$title url=${safeUrl(url)} headers=${headers.keys.joinToString(",")} subs=${subtitles.size}",
        )
        val userHeaders = appContext?.let { MpvConfManager.userHeaderFields(it) }.orEmpty()
        val headerString = (listOf(userHeaders) + headers.entries.map { "${it.key}: ${it.value}" })
            .filter { it.isNotBlank() }
            .joinToString(",")
        runCatching {
            mpvCore.setOptionString("http-header-fields", headerString)
            mpvCore.setOptionString("force-media-title", title)
            mpvCore.setOptionString(
                "start",
                if (startPosition > 0.0) startPosition.toString() else "0",
            )
        }
        _state.update {
            it.copy(
                playing = true,
                title = title,
                error = null,
                position = 0.0,
                duration = 0.0,
                eof = false,
                containerFps = 0.0,
                estimatedFps = 0.0,
                videoWidth = 0,
                videoHeight = 0,
                videoRotation = 0,
                lsfgAutoPassthrough = false,
                lsfgInputFps = 0.0,
                lsfgGeneratedFps = 0.0,
                lsfgOutputFps = 0.0,
                lsfgError = null,
            )
        }
        runCatching { mpvCore.command(arrayOf("loadfile", playableUrl(url), "replace")) }
            .onFailure {
                DiagLog.log("load", "loadfile 失败: ${it.message}")
                _state.update { s -> s.copy(error = it.message) }
        }
        // Always start playback automatically, even if a previous file or the
        // user config left mpv paused.
        runCatching { mpvCore.setPropertyBoolean("pause", false) }
        _state.update { it.copy(playing = true, paused = false) }
    }

    fun stop() {
        if (!initialized) return
        DiagLog.log("player", "stop")
        mainHandler.removeCallbacks(restoreSmoothing)
        mainHandler.removeCallbacks(containerFpsCheck)
        smoothingSuspended = false
        lastSmoothingKey = ""
        runCatching { mpvCore.command(arrayOf("stop")) }
        pendingSubtitles = emptyList()
        videoLoaded = false
        pendingLsfgCommit = null
        pendingStartPosition = 0.0
        _state.update { PlayerState() }
    }

    fun setHardwareDecode(enabled: Boolean) {
        if (!initialized) return
        val value = if (enabled) "mediacodec" else "no"
        DiagLog.log("player", "切换解码模式 hwdec=$value")
        runCatching { mpvCore.setPropertyString("hwdec", value) }
        runCatching { mpvCore.command(arrayOf("video-reload")) }
    }

    /** Recreates the mpv core so an edited mpv.conf takes effect immediately. */
    fun reloadCore() {
        if (!initialized && !created) return
        DiagLog.log("player", "重载 mpv 内核")
        mainHandler.removeCallbacks(restoreSmoothing)
        mainHandler.removeCallbacks(containerFpsCheck)
        smoothingSuspended = false
        lastSmoothingKey = ""
        stopLsfgInternal()
        runCatching { mpvCore.command(arrayOf("stop")) }
        runCatching { mpvCore.detachSurface() }
        runCatching { mpvCore.destroy() }
        mpv = null
        initialized = false
        created = false
        pendingSubtitles = emptyList()
        videoLoaded = false
        pendingLsfgCommit = null
        pendingStartPosition = 0.0
        mpvSurface = null
        appliedVo = ""
        observed.clear()
        _state.value = PlayerState()
    }

    fun togglePause() {
        val cur = runCatching { mpvCore.getPropertyBoolean("pause") }.getOrNull() ?: false
        setPause(!cur)
    }

    fun setPause(paused: Boolean) {
        runCatching { mpvCore.setPropertyBoolean("pause", paused) }
    }

    fun seekBy(seconds: Double) {
        if (fgEnabled) suspendSmoothing()
        runCatching { mpvCore.command(arrayOf("seek", seconds.toString(), "relative")) }
        if (fgEnabled && !_state.value.paused) scheduleRestoreSmoothing(450)
    }

    fun seekTo(seconds: Double) {
        if (fgEnabled) suspendSmoothing()
        runCatching {
            mpvCore.command(arrayOf("seek", seconds.toString(), "absolute", "exact"))
        }
        if (fgEnabled && !_state.value.paused) scheduleRestoreSmoothing(450)
    }

    fun setSpeed(speed: Double) {
        runCatching { mpvCore.setPropertyDouble("speed", speed) }
    }

    fun setVolume(volume: Double) {
        runCatching { mpvCore.setPropertyDouble("volume", volume.coerceIn(0.0, 130.0)) }
    }

    fun setSubtitle(id: String) {
        runCatching { mpvCore.setPropertyString("sid", id) }
    }

    fun setAudio(id: String) {
        runCatching { mpvCore.setPropertyString("aid", id) }
    }

    fun screenshot(context: Context, onResult: (String) -> Unit) {
        if (!initialized) {
            onResult("播放器未初始化")
            return
        }
        val ctx = context.applicationContext
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val tmp = File(ctx.cacheDir, "fxfg-shot-$stamp.png")
        runCatching {
            mpvCore.command(arrayOf("screenshot-to-file", tmp.absolutePath, "video"))
        }.onFailure {
            DiagLog.log("screenshot", "请求失败: ${it.message}")
            onResult("截图失败：${it.message}")
            return
        }
        var attempts = 0
        fun poll() {
            if (tmp.exists() && tmp.length() > 0) {
                saveScreenshotToGallery(ctx, tmp, stamp, onResult)
                return
            }
            attempts++
            if (attempts > 50) {
                tmp.delete()
                onResult("截图超时")
                return
            }
            mainHandler.postDelayed({ poll() }, 100L)
        }
        mainHandler.postDelayed({ poll() }, 100L)
    }

    private fun saveScreenshotToGallery(
        ctx: Context,
        file: File,
        stamp: String,
        onResult: (String) -> Unit,
    ) {
        Thread {
            val name = "FXFG_$stamp.png"
            val msg = runCatching {
                val resolver = ctx.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(
                            MediaStore.Images.Media.RELATIVE_PATH,
                            "Pictures/FXFG MPV",
                        )
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
                val uri = resolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    values,
                ) ?: error("无法写入相册")
                try {
                    val out = resolver.openOutputStream(uri) ?: error("无法打开输出流")
                    out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val done = ContentValues().apply {
                            put(MediaStore.Images.Media.IS_PENDING, 0)
                        }
                        resolver.update(uri, done, null, null)
                    }
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                "截图已保存到相册"
            }.getOrElse {
                DiagLog.log("screenshot", "保存失败: ${it.message}")
                "截图保存失败：${it.message}"
            }
            runCatching { file.delete() }
            mainHandler.post { onResult(msg) }
        }.start()
    }

    fun setSubDelay(seconds: Double) {
        runCatching {
            mpvCore.setPropertyDouble("sub-delay", seconds.coerceIn(-60.0, 60.0))
        }
    }

    fun setSubFontSize(size: Double) {
        runCatching {
            mpvCore.setPropertyString(
                "sub-font-size",
                size.roundToInt().coerceIn(20, 120).toString(),
            )
        }
    }

    fun runCommand(line: String) {
        val argv = MpvCommandParser.parse(line)
        if (argv.isNotEmpty()) {
            runCatching { mpvCore.command(argv.toTypedArray()) }
                .onFailure { Log.e(TAG, "command failed: $line", it) }
        }
    }

    fun runMultiLine(text: String) {
        text.split('\n').map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEach { runCommand(it) }
    }

    fun executeMacro(macro: CustomMacro) {
        val active = isMacroActive(macro)
        if (macro.isToggle && active) {
            if (macro.toggleProperty == "glsl-shaders") {
                runCommand("change-list glsl-shaders clr \"\"")
            }
            return
        }
        runMultiLine(macro.command)
    }

    fun currentShaders(): String = propStr("glsl-shaders") ?: _state.value.shaders

    fun isMacroActive(macro: CustomMacro): Boolean = isMacroActive(macro, currentShaders())

    fun isMacroActive(macro: CustomMacro, shaders: String): Boolean {
        if (!macro.isToggle || macro.toggleProperty != "glsl-shaders") return false
        val markers = shaderMarkers(macro.command)
        return markers.isNotEmpty() && markers.all { shaders.contains(it) }
    }

    private fun shaderMarkers(command: String): List<String> =
        Regex("""([^\s"';]+\.glsl)""").findAll(command)
            .map { it.groupValues[1].substringAfterLast('/') }
            .distinct()
            .toList()

    private fun onEvent(eventId: Int) {
        when (eventId) {
            MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                DiagLog.log("event", "FILE_LOADED")
                _state.update { it.copy(playing = true, error = null) }
                refreshTracks()
                addPendingSubtitles()
                val resumeAt = pendingStartPosition
                pendingStartPosition = 0.0
                if (resumeAt > 0.0) {
                    mainHandler.post {
                        runCatching {
                            mpvCore.command(
                                arrayOf("seek", resumeAt.toString(), "absolute", "exact"),
                            )
                        }
                    }
                }
                mainHandler.postDelayed({
                    videoLoaded = true
                    val commit = pendingLsfgCommit
                    pendingLsfgCommit = null
                    // Let the initial VO finish VIDEO_RECONFIG and apply the
                    // container rotation before we move it to the reader.
                    // Committing straight from FILE_LOADED made autorotate
                    // create the missing lavfi rotate filter.
                    commit?.invoke()
                }, 900L)
            }
            MPVLib.MpvEvent.MPV_EVENT_END_FILE -> {
                onEndFile(reason = -1, error = 0)
            }
            MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG -> {
                DiagLog.log("event", "VIDEO_RECONFIG")
                refreshTracks()
            }
            MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                DiagLog.log("event", "PLAYBACK_RESTART")
                refreshTracks()
            }
        }
    }

    private fun onEndFile(reason: Int, error: Int) {
        DiagLog.log("event", "END_FILE reason=$reason error=$error")
        _state.update { it.copy(playing = false, paused = false) }
    }

    private fun addPendingSubtitles() {
        val subs = pendingSubtitles
        pendingSubtitles = emptyList()
        subs.forEachIndexed { index, sub ->
            DiagLog.log("subtitle", "sub-add ${safeUrl(sub.url)} title=${sub.title}")
            runCatching {
                mpvCore.command(
                    arrayOf(
                        "sub-add",
                        playableUrl(sub.url),
                        if (index == 0) "select" else "auto",
                        sub.title,
                    ),
                )
            }
        }
    }

    /** Routes SAF content:// URIs through mpv's lavf stream (FFmpeg android_content). */
    private fun playableUrl(url: String): String =
        if (url.startsWith("content://")) "lavf://$url" else url

    private fun safeUrl(url: String): String = runCatching {
        val u = java.net.URI(url)
        val base = buildString {
            if (u.scheme != null) append(u.scheme).append("://")
            if (u.host != null) append(u.host)
            if (u.port > 0) append(':').append(u.port)
            append(u.path ?: "")
        }
        if (base.isBlank()) url.substringBefore('?') else base
    }.getOrDefault(url.substringBefore('?'))

    fun refreshTracks() {
        val count = propInt("track-list/count") ?: 0
        val subs = ArrayList<SubtitleTrack>()
        val auds = ArrayList<AudioTrack>()
        for (i in 0 until count) {
            val type = propStr("track-list/$i/type") ?: continue
            val id = propStr("track-list/$i/id") ?: continue
            val lang = propStr("track-list/$i/lang") ?: ""
            val title = propStr("track-list/$i/title") ?: ""
            when (type) {
                "sub" -> {
                    val ext = propStr("track-list/$i/external") == "yes"
                    subs.add(
                        SubtitleTrack(
                            id = id,
                            title = title.ifBlank { if (ext) "外挂字幕 $id" else "字幕 $id" },
                            lang = lang,
                            external = ext,
                        ),
                    )
                }
                "audio" -> auds.add(AudioTrack(id, title.ifBlank { "音轨 $id" }, lang))
            }
        }
        _state.update { it.copy(subtitles = subs, audios = auds) }
    }

    private fun onProp(name: String, value: Any) {
        when (name) {
            "time-pos" -> (value as? Double)?.let { v -> _state.update { it.copy(position = v) } }
            "duration" -> (value as? Double)?.let { v -> _state.update { it.copy(duration = v) } }
            "pause" -> (value as? Boolean)?.let { v ->
                _state.update { it.copy(paused = v) }
                if (fgEnabled) {
                    if (v) {
                        suspendSmoothing()
                    } else {
                        scheduleRestoreSmoothing(180)
                    }
                }
            }
            "speed" -> (value as? Double)?.let { v ->
                _state.update { it.copy(speed = v) }
                if (fgEnabled) {
                    if (abs(v - 1.0) > 0.01) {
                        suspendSmoothing()
                    } else if (!_state.value.paused) {
                        scheduleRestoreSmoothing(150)
                    }
                }
            }
            "volume" -> (value as? Double)?.let { v -> _state.update { it.copy(volume = v) } }
            "media-title" -> (value as? String)?.let { v -> _state.update { it.copy(title = v) } }
            "eof-reached" -> (value as? Boolean)?.let { v -> _state.update { it.copy(eof = v) } }
            "container-fps" -> (value as? Double)?.let { v ->
                if (v > 0.5 && v < 240.0) {
                    _state.update { it.copy(containerFps = v) }
                    if (fgEnabled) {
                        // Debounce: mpv emits several estimates while probing
                        // a file; restarting FXFG on every sample caused
                        // flicker and repeated capture rebuilds.
                        mainHandler.removeCallbacks(containerFpsCheck)
                        mainHandler.postDelayed(containerFpsCheck, 800L)
                    }
                }
            }
            "estimated-vf-fps" -> (value as? Double)?.let { v ->
                _state.update { it.copy(estimatedFps = v) }
            }
            "display-fps" -> (value as? Double)?.let { v ->
                if (v > 0 && v < 300) _state.update { it.copy(displayFps = v) }
            }
            "estimated-display-fps" -> (value as? Double)?.let { v ->
                if (v > 0 && v < 300) {
                    _state.update { it.copy(estimatedDisplayFps = v) }
                }
            }
            "decoder-frame-drop-count" -> (value as? Long)?.let { v ->
                _state.update { it.copy(droppedFrames = v) }
            }
            "frame-drop-count" -> (value as? Long)?.let { v ->
                _state.update { it.copy(voDropFrames = v) }
            }
            "mistimed-frame-count" -> (value as? Long)?.let { v ->
                _state.update { it.copy(mistimedFrames = v) }
            }
            "sid" -> (value as? String)?.let { v -> _state.update { it.copy(activeSubId = v) } }
            "aid" -> (value as? String)?.let { v -> _state.update { it.copy(activeAudioId = v) } }
            "sub-delay" -> (value as? Double)?.let { v -> _state.update { it.copy(subDelay = v) } }
            "sub-font-size" -> (value as? Long)?.let { v ->
                _state.update { it.copy(subFontSize = v.toDouble()) }
            }
            "glsl-shaders" -> (value as? String)?.let { v -> _state.update { it.copy(shaders = v) } }
            "video-params/w" -> (value as? Long)?.let { v ->
                _state.update { it.copy(videoWidth = v.toInt()) }
                if (fgEnabled) applyFrameGenOutput(force = false)
            }
            "video-params/h" -> (value as? Long)?.let { v ->
                _state.update { it.copy(videoHeight = v.toInt()) }
                if (fgEnabled) applyFrameGenOutput(force = false)
            }
            "video-params/rotate" -> (value as? Long)?.let { v ->
                _state.update { it.copy(videoRotation = v.toInt()) }
            }
            else -> Unit
        }
    }

    private fun propInt(name: String): Int? = runCatching { mpvCore.getPropertyInt(name) }.getOrNull()
    private fun propStr(name: String): String? =
        runCatching { mpvCore.getPropertyString(name) }.getOrNull()

    fun setFrameGenRuntime(config: FrameGenConfig) {
        val normalized = config.copy(multiplier = config.multiplier.coerceIn(2, 6))
        fgEnabled = normalized.enabled
        fgMultiplier = normalized.multiplier
        fgFillDisplay = normalized.fillDisplay
        fgHalfFlow = normalized.halfFlow
        fgPerformance = normalized.performanceMode
        fgWideMotion = normalized.wideMotion
        fgGpuTiming = normalized.gpuTiming
        fgConfig = normalized
        appContext?.let(::ensureThermalMonitor)
        refreshThermalState()
        deviceRefreshRate = readRefreshRate()
        mainHandler.removeCallbacks(restoreSmoothing)
        mainHandler.removeCallbacks(containerFpsCheck)
        smoothingSuspended = false
        applyRuntimeBypass()
        applyFrameGenOutput(force = true)
    }

    /**
     * Keep mpv in plain audio-sync mode. Real FXFG now owns presentation;
     * enabling mpv's display-resample interpolation at the same time would
     * mix two different frame-generation paths and corrupt pacing. The output
     * SurfaceView is asked for the panel refresh rate only when FXFG is active.
     */
    private fun applySmoothing(enabled: Boolean, force: Boolean = false) {
        if (!initialized) return
        deviceRefreshRate = readRefreshRate()
        val target = if (enabled) deviceRefreshRate else 0.0
        applySurfaceFrameRate(target)
        val key = "$enabled|$deviceRefreshRate"
        if (!force && key == lastSmoothingKey) return

        runCatching {
            mpvCore.setPropertyString("video-sync", "audio")
            mpvCore.setPropertyString("interpolation", "no")
            mpvCore.setPropertyString("tscale", "oversample")
        }.onFailure { DiagLog.log("player", "applySmoothing failed: ${it.message}") }

        runCatching {
            mpvCore.command(arrayOf("set", "options/display-fps-override", "0"))
        }.onFailure { DiagLog.log("player", "display-fps-override=0 失败: ${it.message}") }
        applyRuntimeBypass()
        lastSmoothingKey = key
        DiagLog.log(
            "player",
            "output enabled=$enabled refresh=$deviceRefreshRate lsfg=$lsfgActive",
        )
    }

    private fun suspendSmoothing() {
        if (!initialized || !fgEnabled) return
        mainHandler.removeCallbacks(restoreSmoothing)
        smoothingSuspended = true
        lastSmoothingKey = ""
        runCatching {
            mpvCore.setPropertyString("interpolation", "no")
            mpvCore.setPropertyString("video-sync", "audio")
        }.onFailure { DiagLog.log("player", "suspendSmoothing failed: ${it.message}") }
        applyRuntimeBypass()
    }

    private fun scheduleRestoreSmoothing(delayMs: Long) {
        if (!initialized || !fgEnabled) return
        mainHandler.removeCallbacks(restoreSmoothing)
        mainHandler.postDelayed(restoreSmoothing, delayMs)
    }

    /**
     * Ask the compositor to switch the panel to the requested frame rate.
     * Without this, the Surface is always composited at the panel's maximum
     * refresh rate even if mpv only presents 60/90 unique frames per second.
     */
    private fun applySurfaceFrameRate(fps: Double) {
        if (Build.VERSION.SDK_INT < 30) return
        val surface = currentSurface ?: return
        if (fps == lastSurfaceFrameRate) return
        runCatching {
            if (fps > 0) {
                surface.setFrameRate(
                    fps.toFloat(),
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                )
            } else {
                surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
            lastSurfaceFrameRate = fps
            DiagLog.log("player", "surface.setFrameRate(${fps.toFloat()})")
        }.onFailure { DiagLog.log("player", "setFrameRate 失败: ${it.message}") }
    }

    private fun readRefreshRate(): Double {
        val ctx = appContext ?: return 0.0
        return runCatching {
            val dm = ctx.getSystemService(Context.DISPLAY_SERVICE)
                as android.hardware.display.DisplayManager
            val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val modes = display?.supportedModes.orEmpty()
            val max = modes.maxOfOrNull { it.refreshRate.toDouble() } ?: 0.0
            if (max > 1.0) max else (display?.refreshRate ?: 0f).toDouble()
        }.getOrDefault(0.0)
    }
}
