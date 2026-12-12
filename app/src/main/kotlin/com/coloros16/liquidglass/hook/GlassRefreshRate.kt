package com.coloros16.liquidglass.hook

import android.os.Build
import android.os.Looper
import android.view.View

internal object GlassRefreshRate {
    const val TARGET_HZ = 120
    const val TICK_MS = 1_000L / TARGET_HZ
    private const val FRAME_NANOS = 1_000_000_000L / TARGET_HZ
    private val rate = TARGET_HZ.toFloat()

    /** Let the compositor vote on frames already being drawn by a glass host. */
    fun request(view: View?) {
        if (Build.VERSION.SDK_INT < 36 || view == null || !view.isAttachedToWindow ||
            Looper.myLooper() != Looper.getMainLooper()) return
        runCatching { if (view.requestedFrameRate != rate) view.requestedFrameRate = rate }
    }

    fun waitNanos(now: Long, lastStart: Long, sameScene: Boolean): Long =
        if (!sameScene || lastStart == 0L) 0L else (FRAME_NANOS - (now - lastStart)).coerceAtLeast(0L)
}
