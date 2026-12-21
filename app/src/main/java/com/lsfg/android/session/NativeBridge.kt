package com.lsfg.android.session

import android.hardware.HardwareBuffer
import android.view.Surface

/**
 * JNI entry points into libfxfg-android.so.
 * Implementations live in app/src/main/cpp/fxfg_jni.cpp.
 *
 * Every method returns a simple result so the Kotlin side can surface errors in the UI
 * without throwing across JNI.
 */
object NativeBridge {

    init {
        System.loadLibrary("fxfg-android")
    }

    /** Returns the libfxfg-android.so build version string. Used as a cheap sanity check. */
    external fun nativeVersion(): String

    /**
     * Installs native signal handlers (SIGSEGV/SIGABRT/SIGBUS/SIGFPE/SIGILL) that write a
     * crash report to [crashPath] and mirror every native LOG* call into [logPath].
     * Idempotent — subsequent calls are no-ops. Call once, early, from Application.onCreate.
     */
    external fun initCrashReporter(crashPath: String, logPath: String)

    /**
     * Initialises the Vulkan session and creates a Frayxel FXRT_FLOW realtime stream.
     *
     * [halfFlow] maps to FXRT_HALF_FLOW, [performance] to FXRT_PERFORMANCE,
     * [wideMotion] to FXRT_WIDE_MOTION, and [gpuTiming] to FXRT_TIMING.
     * multiplier is limited to 2..6 by Frayxel.
     */
    external fun initContext(
        cacheDir: String,
        width: Int,
        height: Int,
        multiplier: Int,
        halfFlow: Boolean,
        performance: Boolean,
        wideMotion: Boolean,
        gpuTiming: Boolean,
    ): Int

    /** Last native surface/swapchain geometry (path, extents, pre-rotation). */
    external fun getSwapchainDiag(): String

    /**
     * Attaches the overlay [surface] as the destination for blit of generated frames.
     * Pass null to detach. Safe to call before initContext (it just stashes the window).
     */
    external fun setOutputSurface(surface: Surface?, w: Int, h: Int)

    /**
     * Hands a fresh capture frame (as a [HardwareBuffer]) to the native render loop.
     * The native side acquires its own reference, so the caller may close the source
     * Image/HardwareBuffer immediately after this returns.
     */
    external fun pushFrame(hardwareBuffer: HardwareBuffer, timestampNs: Long)

    /** Atomic counter of frames produced by framegen since the last initContext. */
    external fun getGeneratedFrameCount(): Long

    /**
     * Total frames actually posted to the overlay surface since the last
     * initContext (both real captures AND FXFG-generated frames).
     */
    external fun getPostedFrameCount(): Long

    /**
     * Number of capture frames whose pixel content differs from the previous
     * capture. Computed via an 8×8 luma hash in pushFrame.
     */
    external fun getUniqueCaptureCount(): Long

    /**
     * Average native queue residency time in milliseconds for the last completed profiling window.
     */
    external fun getAverageQueueMs(): Double

    /**
     * Average end-to-end latency in milliseconds (capture-to-display) for the last completed profiling window.
     */
    external fun getAverageLatencyMs(): Double

    /** Latest GPU flow-stage time in milliseconds from FXRT_TIMING (0 when disabled). */
    external fun getGpuFlowMs(): Double

    /** Latest GPU fusion-stage time in milliseconds from FXRT_TIMING (0 when disabled). */
    external fun getGpuFusionMs(): Double

    /**
     * Toggle frame-generation bypass. When true, the native render loop blits
     * the latest captured frame straight to the overlay surface and skips
     * framegen entirely — useful for A/B comparisons against the generated output.
     * Persists across re-inits triggered by other parameter changes.
     */
    external fun setBypass(bypass: Boolean)

    /**
     * Reports the overlay display's vsync period to the native pacing loop
     * (nanoseconds; e.g. 16_666_666 for 60 Hz). Pass 0 to disable.
     */
    external fun setVsyncPeriodNs(periodNs: Long)

    /** Tears down the Vulkan context. Safe to call multiple times. */
    external fun destroyContext()
}
