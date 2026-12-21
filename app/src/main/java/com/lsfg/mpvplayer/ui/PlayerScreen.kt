package com.lsfg.mpvplayer.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings as AndroidSettings
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lsfg.mpvplayer.LsfgApp
import com.lsfg.mpvplayer.data.CustomMacro
import com.lsfg.mpvplayer.data.FrameGenConfig
import com.lsfg.mpvplayer.data.HistoryEntry
import com.lsfg.mpvplayer.data.MediaEntry
import com.lsfg.mpvplayer.data.SettingsStore
import com.lsfg.mpvplayer.player.MpvController
import com.lsfg.mpvplayer.player.PlayerRequest
import com.lsfg.mpvplayer.player.PlayerState
import com.lsfg.mpvplayer.util.findSubtitlesFor
import com.lsfg.mpvplayer.util.formatTime
import com.lsfg.mpvplayer.util.isPlayableMedia
import com.lsfg.mpvplayer.util.sortedEntries
import com.lsfg.mpvplayer.webdav.LocalRepository
import com.lsfg.mpvplayer.webdav.WebDavRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class PlayerSheet { None, Speed, Subtitle, Audio, More }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(request: PlayerRequest, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as LsfgApp
    val settings = app.settings
    val state by MpvController.state.collectAsStateWithLifecycle()
    val view = LocalView.current

    BackHandler { onBack() }

    val initOk = remember { MpvController.ensureInit(context) }
    var currentRequest by rememberSaveable(stateSaver = PlayerRequestSaver) {
        mutableStateOf(request)
    }
    val activeRequest = currentRequest ?: request
    var siblings by remember { mutableStateOf<List<MediaEntry>>(emptyList()) }
    var siblingIndex by remember { mutableStateOf(-1) }
    var loaded by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var sheet by remember { mutableStateOf(PlayerSheet.None) }
    var resumePrompt by remember { mutableStateOf<Double?>(null) }
    var errorDismissed by remember { mutableStateOf(false) }
    var tracksRestoredFor by remember { mutableStateOf("") }
    val orientationMode = remember { settings.orientationMode() }

    fun resolvedHeaders(): Map<String, String> {
        val req = activeRequest
        return if (req.headers.isEmpty() && req.sourceKey.isNotBlank()) {
            settings.headersForSourceKey(req.sourceKey)
        } else {
            req.headers
        }
    }

    fun requestLoad(startAt: Double) {
        val req = activeRequest
        MpvController.load(
            req.title,
            req.url,
            resolvedHeaders(),
            req.subtitles,
            startAt,
        )
    }
    val macros = remember { settings.macros() }
    var fg by remember { mutableStateOf(settings.frameGen()) }
    var fpsOverlayEnabled by remember { mutableStateOf(settings.fpsOverlayEnabled()) }
    val fpsOverlayPosition = remember { settings.fpsOverlayPosition() }
    val audioManager = remember {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    fun systemVolumePercent(): Int {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return 0
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return (current * 100f / max).roundToInt().coerceIn(0, 100)
    }

    fun setSystemVolumePercent(percent: Int) {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val index = (percent.coerceIn(0, 100) / 100f * max).roundToInt().coerceIn(0, max)
        runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
        }
    }

    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val refreshRate = remember {
        runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE)
                as android.hardware.display.DisplayManager
            dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
        }.getOrDefault(0f)
    }

    val lsfgBaseFps: Double = when {
        !state.lsfgActive -> state.containerFps
        state.lsfgInputFps > 0.1 -> state.lsfgInputFps
        state.containerFps > 0 -> state.containerFps
        else -> 0.0
    }
    val presentFps: Double = when {
        state.lsfgActive -> state.lsfgOutputFps
        !fg.enabled -> state.estimatedFps
        fg.fillDisplay -> {
            if (state.displayFps > 0) state.displayFps else refreshRate.toDouble()
        }
        state.containerFps > 0 -> {
            val target = state.containerFps * fg.multiplier
            if (refreshRate > 0) minOf(target, refreshRate.toDouble()) else target
        }
        state.displayFps > 0 -> state.displayFps
        else -> refreshRate.toDouble()
    }
    var gestureHint by remember { mutableStateOf<String?>(null) }
    var hintJob by remember { mutableStateOf<Job?>(null) }
    var longPressActive by remember { mutableStateOf(false) }
    var longPressPrevSpeed by remember { mutableStateOf(1.0) }
    var manualLandscape by remember { mutableStateOf<Boolean?>(null) }

    fun showHint(text: String) {
        gestureHint = text
        hintJob?.cancel()
        hintJob = scope.launch {
            delay(900)
            gestureHint = null
        }
    }

    val landscapeVideo = remember(state.videoWidth, state.videoHeight, state.videoRotation) {
        if (state.videoWidth <= 0 || state.videoHeight <= 0) {
            false
        } else {
            val swapped = state.videoRotation % 180 != 0
            val w = if (swapped) state.videoHeight else state.videoWidth
            val h = if (swapped) state.videoWidth else state.videoHeight
            w > h
        }
    }

    val targetOrientation = when {
        manualLandscape == true -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        manualLandscape == false -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        orientationMode == SettingsStore.ORIENTATION_SYSTEM ->
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        orientationMode == SettingsStore.ORIENTATION_LANDSCAPE ->
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        orientationMode == SettingsStore.ORIENTATION_PORTRAIT ->
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        landscapeVideo -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    LaunchedEffect(targetOrientation) {
        val activity = context as? Activity ?: return@LaunchedEffect
        if (activity.requestedOrientation != targetOrientation) {
            activity.requestedOrientation = targetOrientation
        }
    }

    fun endLongPress() {
        if (!longPressActive) return
        longPressActive = false
        MpvController.setSpeed(longPressPrevSpeed)
    }

    fun playEpisode(entry: MediaEntry, allEntries: List<MediaEntry> = siblings) {
        val key = activeRequest.sourceKey
        val nextReq = PlayerRequest(
            title = entry.name,
            url = entry.url,
            headers = settings.headersForSourceKey(key),
            subtitles = findSubtitlesFor(entry, allEntries),
            sourceKey = key,
        )
        resumePrompt = null
        errorDismissed = false
        currentRequest = nextReq
        loaded = true
        MpvController.load(
            nextReq.title,
            nextReq.url,
            nextReq.headers,
            nextReq.subtitles,
        )
    }

    fun poke() {
        controlsVisible = true
    }

    LaunchedEffect(Unit) {
        MpvController.setFrameGenRuntime(fg)
        val savedDelay = settings.subDelay()
        val savedFont = settings.subFontSize()
        if (savedDelay != 0.0) MpvController.setSubDelay(savedDelay)
        if (savedFont > 0.0) MpvController.setSubFontSize(savedFont)
    }

    LaunchedEffect(activeRequest.url, state.subtitles, state.audios) {
        val url = activeRequest.url
        if (tracksRestoredFor == url) return@LaunchedEffect
        if (state.subtitles.isEmpty() && state.audios.isEmpty()) return@LaunchedEffect
        val memory = settings.savedTracks(url)
        if (memory != null) {
            memory.sid?.let { sid ->
                if (sid == "no" || state.subtitles.any { it.id == sid }) {
                    MpvController.setSubtitle(sid)
                }
            }
            memory.aid?.let { aid ->
                if (aid == "no" || state.audios.any { it.id == aid }) {
                    MpvController.setAudio(aid)
                }
            }
        }
        tracksRestoredFor = url
    }

    LaunchedEffect(resumePrompt) {
        if (resumePrompt != null) {
            delay(12_000)
            resumePrompt = null
        }
    }

    LaunchedEffect(state.error, state.lsfgError) {
        errorDismissed = false
    }

    LaunchedEffect(activeRequest.url, activeRequest.sourceKey) {
        val req = activeRequest
        val list = runCatching {
            loadPlayableSiblings(context.applicationContext, settings, req)
        }.getOrDefault(emptyList())
        siblings = list
        siblingIndex = list.indexOfFirst { it.url == req.url }
    }

    // Record playback history and keep the resume position up to date.
    // Writes are throttled to 30s (plus pause/eof/exit) instead of rewriting
    // the whole JSON list every 10 seconds while playing.
    LaunchedEffect(activeRequest.url) {
        val req = activeRequest
        val url = req.url
        settings.recordHistory(
            HistoryEntry(
                title = req.title,
                url = url,
                sourceKey = req.sourceKey,
            ),
        )
        var lastWriteAt = 0L
        var lastPosition = 0.0
        var lastDuration = 0.0
        var lastEof = false
        try {
            while (true) {
                delay(5_000)
                val s = MpvController.state.value
                lastPosition = s.position
                lastDuration = s.duration
                lastEof = s.eof
                val now = SystemClock.elapsedRealtime()
                if (now - lastWriteAt >= 30_000L || s.paused || s.eof) {
                    if (lastPosition > 0.0 || lastDuration > 0.0) {
                        lastWriteAt = now
                        settings.updateHistoryPosition(
                            url,
                            historyPosition(lastPosition, lastDuration, s.eof),
                            lastDuration,
                        )
                    }
                }
            }
        } finally {
            settings.updateHistoryPosition(
                url,
                historyPosition(lastPosition, lastDuration, lastEof),
                lastDuration,
            )
        }
    }

    // Auto-advance: when a file ends, play the next video in the same folder.
    LaunchedEffect(state.eof, activeRequest.url) {
        if (!state.eof || !settings.autoNextEnabled()) return@LaunchedEffect
        val req = activeRequest
        val list = siblings.ifEmpty {
            runCatching {
                loadPlayableSiblings(context.applicationContext, settings, req)
            }.getOrDefault(emptyList())
        }
        if (list.isEmpty()) return@LaunchedEffect
        val idx = list.indexOfFirst { it.url == req.url }
        val next = list.getOrNull(idx + 1) ?: return@LaunchedEffect
        settings.updateHistoryPosition(req.url, 0.0, state.duration)
        if (list !== siblings) siblings = list
        playEpisode(next, list)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val backgroundPlayMode = remember { settings.backgroundPlayMode() }
    DisposableEffect(lifecycleOwner) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var pausedByFocus = false
        val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    if (!MpvController.state.value.paused) {
                        pausedByFocus = true
                        MpvController.setPause(true)
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    if (pausedByFocus) {
                        pausedByFocus = false
                        MpvController.setPause(false)
                    }
                }
            }
        }
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        fun requestFocus() {
            runCatching { am.requestAudioFocus(focusRequest) }
        }
        requestFocus()
        val noisyReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                MpvController.setPause(true)
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> requestFocus()
                Lifecycle.Event.ON_STOP -> {
                    if (backgroundPlayMode != SettingsStore.BACKGROUND_CONTINUE) {
                        MpvController.setPause(true)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { am.abandonAudioFocusRequest(focusRequest) }
            runCatching { context.unregisterReceiver(noisyReceiver) }
        }
    }

    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        val originalBrightness = window?.attributes?.screenBrightness
            ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        // mpv is left at unity gain; the hardware music stream is the source
        // of truth for the volume gesture so it matches the phone volume UI.
        MpvController.setVolume(100.0)
        onDispose {
            if (longPressActive) {
                longPressActive = false
                MpvController.setSpeed(longPressPrevSpeed)
            }
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window?.let { w ->
                val lp = w.attributes
                lp.screenBrightness = originalBrightness
                w.attributes = lp
            }
            controller?.show(WindowInsetsCompat.Type.systemBars())
            runCatching {
                val s = MpvController.state.value
                settings.updateHistoryPosition(
                    activeRequest.url,
                    historyPosition(s.position, s.duration, s.eof),
                    s.duration,
                )
            }
            MpvController.detachSurface()
            MpvController.stop()
        }
    }

    Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (initOk) {
            AndroidView(
                factory = { ctx ->
                    val surfaceView = SurfaceView(ctx)
                    surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            MpvController.attachDisplaySurface(
                                holder.surface,
                                surfaceView.geometryWidth(holder),
                                surfaceView.geometryHeight(holder),
                            )
                            if (!loaded) {
                                loaded = true
                                val req = activeRequest
                                val startAt = req.startPosition
                                if (startAt > 5.0) resumePrompt = startAt
                                errorDismissed = false
                                MpvController.load(
                                    req.title,
                                    req.url,
                                    resolvedHeaders(),
                                    req.subtitles,
                                    startAt,
                                )
                            }
                        }

                        override fun surfaceChanged(
                            holder: SurfaceHolder,
                            format: Int,
                            width: Int,
                            height: Int,
                        ) {
                            // The callback width/height can still describe the
                            // previous rotation for a short moment (and was
                            // observed to arrive ~1s late, resetting a correct
                            // landscape picture back to the portrait size).
                            // The SurfaceView's own layout bounds are already
                            // in the new orientation, so prefer them.
                            val geometryW = surfaceView.geometryWidth(holder)
                            val geometryH = surfaceView.geometryHeight(holder)
                            com.lsfg.mpvplayer.util.DiagLog.log(
                                "surface",
                                "surfaceChanged ${width}x$height " +
                                    "frame=${holder.surfaceFrame.width()}x" +
                                    "${holder.surfaceFrame.height()} " +
                                    "view=${surfaceView.width}x${surfaceView.height} " +
                                    "use=${geometryW}x$geometryH",
                            )
                            // Rotation may reuse the same Surface (only
                            // surfaceChanged fires). Rebind it explicitly so
                            // FXFG never keeps writing to a stale ANativeWindow
                            // / old capture size.
                            MpvController.attachDisplaySurface(
                                holder.surface,
                                geometryW,
                                geometryH,
                            )
                        }
                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            MpvController.detachSurface()
                        }
                    })
                    surfaceView
                },
                modifier = Modifier
                    .fillMaxSize()
                    // SurfaceHolder.surfaceChanged can lag behind or be
                    // skipped when the Activity handles the rotation itself.
                    // Compose's layout size is authoritative, so sync it here
                    // to make sure mpv/FXFG always recalculates the aspect.
                    .onSizeChanged { size ->
                        if (size.width > 0 && size.height > 0) {
                            MpvController.updateSurfaceSize(size.width, size.height)
                        }
                    },
            )
        } else {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("播放器内核初始化失败", color = Color.White, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "请到 设置 → 诊断与崩溃日志 导出日志后反馈。",
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    // Long-press 2x: require the finger to stay almost still
                    // (8dp) for 700ms so slow swipes are not mistaken for it.
                    val holdDelay = 700L
                    val cancelSlop = 8.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downPos = down.position
                        var elapsed = 0L
                        var armed = true
                        var started = false
                        while (true) {
                            val timeout = (holdDelay - elapsed).coerceAtLeast(16L)
                            val event = if (armed) {
                                withTimeoutOrNull(timeout) { awaitPointerEvent() }
                            } else {
                                awaitPointerEvent()
                            }
                            if (event == null) {
                                started = true
                                armed = false
                                longPressPrevSpeed = MpvController.state.value.speed
                                longPressActive = true
                                MpvController.setSpeed(2.0)
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                continue
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            elapsed = change.uptimeMillis - down.uptimeMillis
                            val dist = hypot(
                                change.position.x - downPos.x,
                                change.position.y - downPos.y,
                            )
                            if (!started && dist > cancelSlop) armed = false
                            if (started && dist > cancelSlop * 4) {
                                endLongPress()
                                started = false
                                armed = false
                            }
                            if (!change.pressed) break
                        }
                        endLongPress()
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            controlsVisible = !controlsVisible
                        },
                        onDoubleTap = {
                            MpvController.togglePause()
                            poke()
                        },
                        // Swallow the platform long press so a hold does not
                        // also register as a single tap on release.
                        onLongPress = { },
                    )
                }
                .pointerInput(Unit) {
                                var seekTarget = 0.0
                                var seekStart = 0.0
                                var startX = 0f
                                var range = 60.0
                                var wasPaused = false
                                var lastSeekAt = 0L

                                detectHorizontalDragGestures(
                                    onDragStart = { offset ->
                                        val s = MpvController.state.value
                                        seekStart = s.position
                                        seekTarget = s.position
                                        startX = offset.x
                                        range = if (s.duration > 0) {
                                            s.duration.coerceAtMost(180.0).coerceAtLeast(30.0)
                                        } else {
                                            60.0
                                        }
                                        wasPaused = s.paused
                                        if (!wasPaused) MpvController.setPause(true)
                                        lastSeekAt = 0L
                                    },
                                    onDragEnd = {
                                        MpvController.seekTo(seekTarget)
                                        if (!wasPaused) MpvController.setPause(false)
                                    },
                                    onDragCancel = {
                                        if (!wasPaused) MpvController.setPause(false)
                                        gestureHint = null
                                    },
                                ) { change, _ ->
                                    change.consume()
                                    val width = size.width.toDouble().coerceAtLeast(1.0)
                                    val delta = (change.position.x - startX) / width * range
                                    val duration = MpvController.state.value.duration
                                    seekTarget = (seekStart + delta).coerceAtLeast(0.0)
                                    if (duration > 0) {
                                        seekTarget = seekTarget.coerceAtMost(duration)
                                    }
                                    val sign = if (delta >= 0) "+" else ""
                                    showHint(
                                        "${formatTime(seekTarget)}  " +
                                            "$sign${delta.roundToInt()}s",
                                    )
                                    val now = SystemClock.uptimeMillis()
                                    if (now - lastSeekAt >= 120) {
                                        lastSeekAt = now
                                        MpvController.seekTo(seekTarget)
                                    }
                                }
                            }
                            .pointerInput(Unit) {
                                var startY = 0f
                                var leftSide = true
                                var startBrightness = 0.5f
                                var startVolume = 0
                                var lastBrightness = -1
                                var lastVolume = -1
                                val window = (context as? Activity)?.window

                                detectVerticalDragGestures(
                                    onDragStart = { offset ->
                                        startY = offset.y
                                        leftSide = offset.x < size.width / 2f
                                        startBrightness = window?.attributes?.screenBrightness
                                            ?.takeIf { it >= 0f }
                                            ?: runCatching {
                                                AndroidSettings.System.getInt(
                                                    context.contentResolver,
                                                    AndroidSettings.System.SCREEN_BRIGHTNESS,
                                                ).toFloat() / 255f
                                            }.getOrDefault(0.5f)
                                        startVolume = systemVolumePercent()
                                        lastBrightness = -1
                                        lastVolume = -1
                                    },
                                    onDragEnd = {},
                                    onDragCancel = {},
                                ) { change, _ ->
                                    change.consume()
                                    val dy = (startY - change.position.y) /
                                        size.height.toFloat().coerceAtLeast(1f)
                                    if (leftSide) {
                                        val value = (startBrightness + dy).coerceIn(0.05f, 1f)
                                        val percent = (value * 100).roundToInt()
                                        if (percent != lastBrightness) {
                                            lastBrightness = percent
                                            window?.let { w ->
                                                val lp = w.attributes
                                                lp.screenBrightness = value
                                                w.attributes = lp
                                            }
                                        }
                                        showHint("亮度 $percent%")
                                    } else {
                                        val percent = (startVolume + dy * 100.0)
                                            .roundToInt()
                                            .coerceIn(0, 100)
                                        if (percent != lastVolume) {
                                            lastVolume = percent
                                            setSystemVolumePercent(percent)
                                        }
                                        showHint("音量 $percent%")
                                    }
                                }
                },
        )

        AnimatedVisibility(visible = controlsVisible, enter = fadeIn(), exit = fadeOut()) {
            PlayerControls(
                state = state,
                title = activeRequest.title,
                macros = macros,
                fg = fg,
                onBack = onBack,
                onSeek = { MpvController.seekTo(it) },
                onTogglePause = { MpvController.togglePause(); poke() },
                onSpeed = { MpvController.setSpeed(it); poke() },
                onSubtitle = { MpvController.setSubtitle(it); poke() },
                onAudio = { MpvController.setAudio(it); poke() },
                onMacro = { MpvController.executeMacro(it); poke() },
                onRotate = {
                    val currentlyLandscape = context.resources.configuration.orientation ==
                        Configuration.ORIENTATION_LANDSCAPE
                    manualLandscape = !currentlyLandscape
                },
                hasPrevious = siblingIndex > 0,
                hasNext = siblingIndex in 0 until siblings.lastIndex,
                onPrevious = {
                    if (siblingIndex > 0) playEpisode(siblings[siblingIndex - 1])
                },
                onNext = {
                    if (siblingIndex in 0 until siblings.lastIndex) {
                        playEpisode(siblings[siblingIndex + 1])
                    }
                },
                onOpenSheet = { sheet = it; poke() },
            )
        }

        gestureHint?.let { hint ->
            Text(
                hint,
                color = Color.White,
                fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(
                        Color.Black.copy(alpha = 0.62f),
                        RoundedCornerShape(12.dp),
                    )
                    .padding(horizontal = 18.dp, vertical = 9.dp),
            )
        }

        if (fpsOverlayEnabled && state.playing) {
            val isTop = fpsOverlayPosition.startsWith("top_")
            val isBottom = fpsOverlayPosition.startsWith("bottom_")
            FpsBadge(
                base = lsfgBaseFps,
                delivered = presentFps,
                modifier = Modifier
                    .align(fpsOverlayAlignment(fpsOverlayPosition))
                    .padding(12.dp)
                    .padding(
                        top = if (isTop && controlsVisible) 52.dp else 0.dp,
                        bottom = if (isBottom && controlsVisible) 138.dp else 0.dp,
                    ),
            )
        }

        resumePrompt?.let { pos ->
            if (loaded) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            start = 16.dp,
                            end = 16.dp,
                            bottom = if (controlsVisible) 150.dp else 48.dp,
                        ),
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xE6222222),
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "已从 ${formatTime(pos)} 继续播放",
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            MpvController.seekTo(0.0)
                            settings.updateHistoryPosition(
                                activeRequest.url,
                                0.0,
                                state.duration,
                            )
                            resumePrompt = null
                            showHint("已从头开始播放")
                        }) { Text("从头开始", color = MaterialTheme.colorScheme.primary) }
                        TextButton(onClick = { resumePrompt = null }) {
                            Text("知道了", color = Color.White.copy(alpha = 0.8f))
                        }
                    }
                }
            }
        }

        val playerError = listOfNotNull(state.error, state.lsfgError).joinToString("\n")
        if (playerError.isNotBlank() && !errorDismissed) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        bottom = if (controlsVisible) 150.dp else 64.dp,
                    ),
                shape = RoundedCornerShape(14.dp),
                color = Color(0xEE2A1D1D),
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(
                        playerError,
                        color = Color(0xFFFFB4AB),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.lsfgError != null && fg.enabled) {
                            TextButton(onClick = {
                                val updated = fg.copy(enabled = false)
                                fg = updated
                                settings.saveFrameGen(updated)
                                MpvController.setFrameGenRuntime(updated)
                                errorDismissed = true
                            }) { Text("关闭插帧", color = Color.White) }
                            TextButton(onClick = {
                                val updated = fg.copy(
                                    enabled = true,
                                    fillDisplay = false,
                                    multiplier = 2,
                                    bypass = false,
                                )
                                fg = updated
                                settings.saveFrameGen(updated)
                                MpvController.setFrameGenRuntime(updated)
                                resumePrompt = null
                                errorDismissed = true
                                showHint("已切换为固定 2× 重试")
                            }) { Text("2× 重试", color = Color.White) }
                        }
                        if (state.error != null) {
                            TextButton(onClick = {
                                errorDismissed = true
                                loaded = true
                                val req = activeRequest
                                resumePrompt = null
                                MpvController.load(
                                    req.title,
                                    req.url,
                                    resolvedHeaders(),
                                    req.subtitles,
                                    req.startPosition,
                                )
                                showHint("正在重试")
                            }) { Text("重试", color = Color.White) }
                            TextButton(onClick = {
                                MpvController.setHardwareDecode(false)
                                errorDismissed = true
                                val req = activeRequest
                                val at = state.position.coerceAtLeast(0.0)
                                resumePrompt = null
                                MpvController.load(
                                    req.title,
                                    req.url,
                                    resolvedHeaders(),
                                    req.subtitles,
                                    at,
                                )
                                showHint("已切换软件解码重试")
                            }) { Text("软件解码重试", color = Color.White) }
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { errorDismissed = true }) {
                            Text("忽略", color = Color.White.copy(alpha = 0.75f))
                        }
                    }
                }
            }
        }
    }

    if (sheet != PlayerSheet.None) {
        PlayerSidePanel(onDismiss = { sheet = PlayerSheet.None }) {
            when (sheet) {
                PlayerSheet.Speed -> SpeedSheet(state.speed) {
                    MpvController.setSpeed(it); sheet = PlayerSheet.None
                }
                PlayerSheet.Subtitle -> SubtitleSheet(
                    state = state,
                    onPick = {
                        MpvController.setSubtitle(it)
                        settings.setSavedSubtitle(activeRequest.url, it)
                        sheet = PlayerSheet.None
                    },
                    onDelayChange = {
                        val delay = (state.subDelay + it).coerceIn(-60.0, 60.0)
                        MpvController.setSubDelay(delay)
                        settings.setSubDelay(delay)
                    },
                    onFontSizeChange = {
                        val size = (state.subFontSize + it).coerceIn(20.0, 120.0)
                        MpvController.setSubFontSize(size)
                        settings.setSubFontSize(size)
                    },
                )
                PlayerSheet.Audio -> AudioSheet(state) {
                    MpvController.setAudio(it)
                    settings.setSavedAudio(activeRequest.url, it)
                    sheet = PlayerSheet.None
                }
                PlayerSheet.More -> MoreSheet(
                    state = state,
                    fg = fg,
                    fpsOverlayEnabled = fpsOverlayEnabled,
                    presentFps = presentFps,
                    refreshRate = refreshRate.toDouble(),
                    onFpsOverlayToggle = {
                        fpsOverlayEnabled = it
                        settings.setFpsOverlayEnabled(it)
                    },
                    onFgChange = {
                        fg = it
                        settings.saveFrameGen(it)
                        MpvController.setFrameGenRuntime(it)
                    },
                    onScreenshot = {
                        MpvController.screenshot(context) { showHint(it) }
                    },
                )
                PlayerSheet.None -> Unit
            }
        }
    }
    }
}

private fun historyPosition(position: Double, duration: Double, eof: Boolean): Double {
    if (eof) return 0.0
    if (duration <= 0.0) return position.coerceAtLeast(0.0)
    if (position >= duration - 5.0 || position / duration >= 0.95) return 0.0
    return position.coerceAtLeast(0.0)
}

private fun SurfaceView.geometryWidth(holder: SurfaceHolder): Int =
    width.takeIf { it > 0 } ?: holder.surfaceFrame.width()

private fun SurfaceView.geometryHeight(holder: SurfaceHolder): Int =
    height.takeIf { it > 0 } ?: holder.surfaceFrame.height()

private suspend fun loadPlayableSiblings(
    context: Context,
    settings: SettingsStore,
    req: PlayerRequest,
): List<MediaEntry> {
    val key = req.sourceKey
    val entries = when {
        key.startsWith("w:") -> {
            val conn = settings.connections().firstOrNull { "w:${it.id}" == key }
                ?: return emptyList()
            val parent = req.url.substringBeforeLast('/', "")
            if (parent.isBlank()) return emptyList()
            val folder = if (parent.endsWith("/")) parent else "$parent/"
            WebDavRepository.list(conn, settings.passwordOf(conn), folder)
        }
        key.startsWith("l:") -> {
            val root = settings.localRoots().firstOrNull { "l:${it.id}" == key }
                ?: return emptyList()
            val treeUri = Uri.parse(root.treeUri)
            val fileUri = Uri.parse(req.url)
            val fileDocId = runCatching {
                DocumentsContract.getDocumentId(fileUri)
            }.getOrNull() ?: return emptyList()
            val parentId = fileDocId.substringBeforeLast('/', "")
            val parentUri = if (parentId.isBlank() || parentId == fileDocId) {
                treeUri
            } else {
                DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
            }
            LocalRepository.list(context, root.treeUri, parentUri.toString())
        }
        else -> return emptyList()
    }
    return sortedEntries(
        entries.filter { !it.isDirectory && isPlayableMedia(it.name) },
        asc = true,
    )
}

private fun fpsOverlayAlignment(position: String): Alignment = when (position) {
    SettingsStore.FPS_POSITION_TOP_LEFT -> Alignment.TopStart
    SettingsStore.FPS_POSITION_TOP_CENTER -> Alignment.TopCenter
    SettingsStore.FPS_POSITION_BOTTOM_LEFT -> Alignment.BottomStart
    SettingsStore.FPS_POSITION_BOTTOM_CENTER -> Alignment.BottomCenter
    SettingsStore.FPS_POSITION_BOTTOM_RIGHT -> Alignment.BottomEnd
    else -> Alignment.TopEnd
}

@Composable
private fun FpsBadge(base: Double, delivered: Double, modifier: Modifier = Modifier) {
    val source = base.roundToInt()
    val output = delivered.roundToInt()
    if (source <= 0 && output <= 0) return
    val active = source > 0 && output >= source * 1.15
    val low = source > 0 && output > 0 && output < source * 0.85
    val dotColor = when {
        active -> Color(0xFF69F0AE)
        low -> Color(0xFFFFB74D)
        else -> Color.White.copy(alpha = 0.85f)
    }
    val text = if (source > 0 && output > 0) "$source→$output" else "${if (source > 0) source else output}"
    Row(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).background(dotColor, CircleShape))
        Spacer(Modifier.size(5.dp))
        Text(
            text,
            color = Color.White,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            lineHeight = 11.sp,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerControls(
    state: PlayerState,
    title: String,
    macros: List<CustomMacro>,
    fg: FrameGenConfig,
    onBack: () -> Unit,
    onSeek: (Double) -> Unit,
    onTogglePause: () -> Unit,
    onSpeed: (Double) -> Unit,
    onSubtitle: (String) -> Unit,
    onAudio: (String) -> Unit,
    onMacro: (CustomMacro) -> Unit,
    onRotate: () -> Unit,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onOpenSheet: (PlayerSheet) -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.7f),
                    0.3f to Color.Transparent,
                    0.6f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.85f),
                ),
            ),
    ) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircleIconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        title.ifBlank { state.title },
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    val meta = buildString {
                        if (state.videoWidth > 0) append("${state.videoWidth}×${state.videoHeight}")
                        if (state.containerFps > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("%.2f fps".format(state.containerFps))
                        }
                        if (fg.enabled) {
                            if (isNotEmpty()) append(" · ")
                            val shownMultiplier = if (state.lsfgActive) {
                                state.lsfgMultiplier
                            } else {
                                fg.multiplier
                            }
                            append(
                                when {
                                    state.lsfgActive -> "FXFG ${shownMultiplier}×"
                                    state.lsfgAutoPassthrough -> "FXFG 自动直通"
                                    else -> "FXFG 准备中"
                                },
                            )
                        }
                    }
                    if (meta.isNotBlank()) {
                        Text(
                            meta,
                            color = Color.White.copy(alpha = 0.65f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                CircleIconButton(onClick = { onOpenSheet(PlayerSheet.More) }) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "更多",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            Spacer(Modifier.weight(1f))

            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp)) {
                if (macros.isNotEmpty()) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        macros.forEach { macro ->
                            FilterChip(
                                selected = MpvController.isMacroActive(macro, state.shaders),
                                onClick = { onMacro(macro) },
                                label = { Text(macro.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = Color.White.copy(alpha = 0.14f),
                                    labelColor = Color.White,
                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { onOpenSheet(PlayerSheet.Speed) }) {
                        Icon(Icons.Filled.Speed, contentDescription = null, tint = Color.White)
                        Spacer(Modifier.size(4.dp))
                        Text("${"%.2g".format(state.speed)}×", color = Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { onOpenSheet(PlayerSheet.Subtitle) }) {
                        Icon(Icons.Filled.Subtitles, contentDescription = "字幕", tint = Color.White)
                    }
                    IconButton(onClick = { onOpenSheet(PlayerSheet.Audio) }) {
                        Icon(Icons.Filled.Audiotrack, contentDescription = "音轨", tint = Color.White)
                    }
                    IconButton(onClick = onRotate) {
                        Icon(
                            Icons.Filled.ScreenRotation,
                            contentDescription = "旋转屏幕",
                            tint = Color.White,
                        )
                    }
                }
                SeekBarRow(
                    state = state,
                    hasPrevious = hasPrevious,
                    hasNext = hasNext,
                    onPrevious = onPrevious,
                    onNext = onNext,
                    onTogglePause = onTogglePause,
                    onSeek = { onSeek(it) },
                )
            }
        }
    }
}

@Composable
private fun CircleIconButton(
    size: Dp = 46.dp,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.35f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun SeekBarRow(
    state: PlayerState,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onTogglePause: () -> Unit,
    onSeek: (Double) -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf(0f) }
    val duration = state.duration
    val fraction = when {
        dragging -> dragFraction
        duration > 0 -> (state.position / duration).toFloat().coerceIn(0f, 1f)
        else -> 0f
    }
    val current = if (dragging) dragFraction.toDouble() * duration else state.position
    Row(
        Modifier.fillMaxWidth().height(36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(30.dp)
                .clickable(enabled = hasPrevious, onClick = onPrevious),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.SkipPrevious,
                contentDescription = "上一集",
                tint = Color.White.copy(alpha = if (hasPrevious) 0.95f else 0.3f),
                modifier = Modifier.size(20.dp),
            )
        }
        Box(
            Modifier
                .size(32.dp)
                .clickable(onClick = onTogglePause),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (state.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                contentDescription = if (state.paused) "播放" else "暂停",
                tint = Color.White,
                modifier = Modifier.size(24.dp),
            )
        }
        Box(
            Modifier
                .size(30.dp)
                .clickable(enabled = hasNext, onClick = onNext),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.SkipNext,
                contentDescription = "下一集",
                tint = Color.White.copy(alpha = if (hasNext) 0.95f else 0.3f),
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.size(4.dp))
        Text(
            formatTime(current),
            color = Color.White,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
        )
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .height(30.dp)
                .padding(horizontal = 10.dp)
                .pointerInput(duration) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragging = true
                            dragFraction = (offset.x / size.width.toFloat())
                                .coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            dragging = false
                            onSeek(dragFraction.toDouble() * duration)
                        },
                        onDragCancel = { dragging = false },
                    ) { change, _ ->
                        change.consume()
                        dragFraction = (change.position.x / size.width.toFloat())
                            .coerceIn(0f, 1f)
                    }
                }
                .pointerInput(duration) {
                    detectTapGestures { offset ->
                        val f = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onSeek(f.toDouble() * duration)
                    }
                },
        ) {
            val thumbSize = 14.dp
            val trackWidth = maxWidth
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.28f)),
            )
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = (trackWidth - thumbSize) * fraction)
                    .size(thumbSize)
                    .clip(CircleShape)
                    .background(Color.White),
            )
        }
        Text(
            formatTime(duration),
            color = Color.White,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
        )
    }
}

@Composable
private fun PlayerSidePanel(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    // Render in the Activity window instead of a Dialog. A Dialog has its
    // own Window whose bounds can lag behind a forced orientation change;
    // that made the right-half panel measure against stale portrait size and
    // clipped the text after rotating to landscape.
    Box(Modifier.fillMaxSize()) {
        BackHandler { onDismiss() }
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.24f))
                .clickable(onClick = onDismiss),
        )
        Surface(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .fillMaxWidth(0.5f),
            shape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
        ) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                content()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedSheet(current: Double, onPick: (Double) -> Unit) {
    val speeds = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0)
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text("播放速度", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            speeds.forEach { s ->
                FilterChip(
                    selected = kotlin.math.abs(current - s) < 0.01,
                    onClick = { onPick(s) },
                    label = { Text("${"%.2g".format(s)}×") },
                )
            }
        }
    }
}

@Composable
private fun SubtitleSheet(
    state: PlayerState,
    onPick: (String) -> Unit,
    onDelayChange: (Double) -> Unit,
    onFontSizeChange: (Double) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text("字幕", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("延迟", modifier = Modifier.weight(1f))
            TextButton(onClick = { onDelayChange(-0.5) }) { Text("-0.5s") }
            Text(
                "%+.1fs".format(state.subDelay),
                style = MaterialTheme.typography.labelMedium,
            )
            TextButton(onClick = { onDelayChange(0.5) }) { Text("+0.5s") }
            TextButton(onClick = { onDelayChange(-state.subDelay) }) { Text("归零") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("字号", modifier = Modifier.weight(1f))
            TextButton(onClick = { onFontSizeChange(-4.0) }) { Text("A-") }
            Text(
                state.subFontSize.roundToInt().toString(),
                style = MaterialTheme.typography.labelMedium,
            )
            TextButton(onClick = { onFontSizeChange(4.0) }) { Text("A+") }
        }
        Spacer(Modifier.height(8.dp))
        TrackRow("关闭字幕", state.activeSubId == "no") { onPick("no") }
        state.subtitles.forEach { t ->
            TrackRow(
                buildString {
                    append(t.title)
                    if (t.lang.isNotBlank()) append(" [${t.lang}]")
                    if (t.external) append(" · 外挂")
                },
                state.activeSubId == t.id,
            ) { onPick(t.id) }
        }
    }
}

@Composable
private fun AudioSheet(state: PlayerState, onPick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text("音轨", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        state.audios.forEach { t ->
            TrackRow(
                buildString {
                    append(t.title)
                    if (t.lang.isNotBlank()) append(" [${t.lang}]")
                },
                state.activeAudioId == t.id,
            ) { onPick(t.id) }
        }
        if (state.audios.isEmpty()) Text("没有可切换的音轨")
    }
}

@Composable
private fun TrackRow(label: String, active: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text(
            label,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoreSheet(
    state: PlayerState,
    fg: FrameGenConfig,
    fpsOverlayEnabled: Boolean,
    presentFps: Double,
    refreshRate: Double,
    onFpsOverlayToggle: (Boolean) -> Unit,
    onFgChange: (FrameGenConfig) -> Unit,
    onScreenshot: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("播放信息", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onScreenshot) { Text("截图到相册") }
        }
        Spacer(Modifier.height(8.dp))
        InfoLine("分辨率", if (state.videoWidth > 0) "${state.videoWidth}×${state.videoHeight}" else "—")
        InfoLine("源帧率", if (state.containerFps > 0) "%.2f fps".format(state.containerFps) else "—")
        InfoLine("解码估计帧率", if (state.estimatedFps > 0) "%.2f fps".format(state.estimatedFps) else "—")
        InfoLine("mpv 显示帧率", if (state.displayFps > 0) "%.2f fps".format(state.displayFps) else "—")
        InfoLine(
            "估算显示帧率",
            if (state.estimatedDisplayFps > 0) "%.2f fps".format(state.estimatedDisplayFps) else "—",
        )
        InfoLine("手机刷新率", if (refreshRate > 0) "%.2f Hz".format(refreshRate) else "—")
        InfoLine(
            "FXFG 状态",
            when {
                state.lsfgActive -> "运行中 ${state.lsfgMultiplier}×"
                state.lsfgStarting -> "初始化中…"
                state.lsfgAutoPassthrough -> "自动直通（源帧率已接近刷新率）"
                state.lsfgError != null -> "未启用（直通）"
                else -> "关闭"
            },
        )
        if (state.lsfgActive) {
            InfoLine("FXFG 输入帧率", "%.2f fps".format(state.lsfgInputFps))
            InfoLine("FXFG 生成帧率", "%.2f fps".format(state.lsfgGeneratedFps))
            InfoLine("FXFG 输出帧率", "%.2f fps".format(state.lsfgOutputFps))
            InfoLine("FXFG 平均延迟", "%.2f ms".format(state.lsfgLatencyMs))
            if (state.lsfgFlowMs > 0.0 || state.lsfgFusionMs > 0.0) {
                InfoLine("GPU 光流耗时", "%.2f ms".format(state.lsfgFlowMs))
                InfoLine("GPU 融合耗时", "%.2f ms".format(state.lsfgFusionMs))
            }
        } else {
            InfoLine("呈现帧率（估算）", if (presentFps > 0) "%.2f fps".format(presentFps) else "—")
        }
        InfoLine("解码丢帧", state.droppedFrames.toString())
        InfoLine("渲染丢帧", state.voDropFrames.toString())
        InfoLine("错时帧", state.mistimedFrames.toString())
        InfoLine("速度", "%.2g×".format(state.speed))
        Spacer(Modifier.height(6.dp))
        Text(
            if (state.lsfgActive) {
                "FXFG 帧数来自 native 呈现计数：输入/生成/输出分别统计真实帧与插值帧。" +
                    "系统合成刷新率只表示屏幕刷新，不代表生成帧数。"
            } else if (state.lsfgAutoPassthrough) {
                "自动模式：源帧率已经接近屏幕刷新率，无需插帧，已自动直通以节省 GPU。" +
                    "需要强制插帧可改为固定倍率。"
            } else {
                "当前未运行真实 FXFG，显示为直通或 mpv 估算值。" +
                    "请先启用插帧并确认 FXFG 原生库已加载。"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(16.dp))
        Text("Frayxel 插帧", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("启用", modifier = Modifier.weight(1f))
            Switch(
                checked = fg.enabled,
                onCheckedChange = { onFgChange(fg.copy(enabled = it)) },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("实时帧率胶囊", modifier = Modifier.weight(1f))
            Switch(
                checked = fpsOverlayEnabled,
                onCheckedChange = onFpsOverlayToggle,
            )
        }
        if (fg.enabled) {
            Spacer(Modifier.height(8.dp))
            Text("输出倍率", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = fg.fillDisplay,
                    onClick = { onFgChange(fg.copy(fillDisplay = true)) },
                    label = { Text("自动") },
                )
                (2..6).forEach { m ->
                    FilterChip(
                        selected = !fg.fillDisplay && fg.multiplier == m,
                        onClick = {
                            onFgChange(fg.copy(fillDisplay = false, multiplier = m))
                        },
                        label = { Text("${m}×") },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("着色器变体", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = !fg.performanceMode,
                    onClick = { onFgChange(fg.copy(performanceMode = false)) },
                    label = { Text("标准") },
                )
                FilterChip(
                    selected = fg.performanceMode,
                    onClick = { onFgChange(fg.copy(performanceMode = true)) },
                    label = { Text("性能") },
                )
            }
            Spacer(Modifier.height(8.dp))
            Text("光流分辨率", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = !fg.halfFlow,
                    onClick = { onFgChange(fg.copy(halfFlow = false)) },
                    label = { Text("全分辨率") },
                )
                FilterChip(
                    selected = fg.halfFlow,
                    onClick = { onFgChange(fg.copy(halfFlow = true)) },
                    label = { Text("半分辨率") },
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("宽域运动（FXRT_WIDE_MOTION）", modifier = Modifier.weight(1f))
                Switch(
                    checked = fg.wideMotion,
                    onCheckedChange = { onFgChange(fg.copy(wideMotion = it)) },
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("GPU 计时（FXRT_TIMING）", modifier = Modifier.weight(1f))
                Switch(
                    checked = fg.gpuTiming,
                    onCheckedChange = { onFgChange(fg.copy(gpuTiming = it)) },
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("直通对比（Bypass）", modifier = Modifier.weight(1f))
                Switch(
                    checked = fg.bypass,
                    onCheckedChange = { onFgChange(fg.copy(bypass = it)) },
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (state.lsfgActive) {
                    "Frayxel 已运行：实际倍率 ${state.lsfgMultiplier}×，" +
                        "${if (fg.halfFlow) "半" else "全"}分辨率光流，" +
                        "${if (fg.performanceMode) "性能" else "标准"}着色器。"
                } else if (fg.fillDisplay) {
                    "自动补满：按源帧率和屏幕刷新率选择 2×~6×。"
                } else {
                    "固定按源帧率 ×${fg.multiplier} 生成，实际倍率不超过屏幕刷新率。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "宽域运动开启长距离搜索；GPU 计时在播放信息中显示光流/融合耗时。" +
                    "切换帧生成参数会重新初始化 FXFG。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(10.dp))
        val context = LocalContext.current
        TextButton(
            onClick = {
                val report = com.lsfg.mpvplayer.util.DiagLog.exportShareReport(context)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "FXFG Player 运行日志")
                    putExtra(Intent.EXTRA_TEXT, report)
                }
                context.startActivity(
                    Intent.createChooser(intent, "分享运行日志"),
                )
            },
        ) {
            Text("导出 / 分享运行日志")
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            modifier = Modifier.weight(1.2f),
            textAlign = TextAlign.End,
        )
    }
}
