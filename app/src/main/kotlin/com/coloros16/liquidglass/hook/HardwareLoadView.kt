package com.coloros16.liquidglass.hook

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.roundToInt

internal class HardwareLoadView(context: Context, private val visibilityChanged: () -> Unit) : View(context) {
    data class Sample(
        val cpu: Int?, val gpu: Int?,
        val cpuClock: HardwareReadings.Clock?, val gpuClock: HardwareReadings.Clock?,
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val ring = RectF()
    private var sample = Sample(null, null, null, null)
    private var tint = Color.WHITE

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        describe()
    }

    fun show(next: Sample) {
        if (sample == next) return
        sample = next
        describe()
        invalidate()
    }

    fun tint(color: Int) {
        if (color == tint) return
        tint = color
        invalidate()
    }

    private fun describe() {
        val chinese = resources.configuration.locales[0]?.language == "zh"
        val unknown = if (chinese) "不可用" else "unavailable"
        fun label(load: Int?, clock: HardwareReadings.Clock?): String {
            val loadText = load?.let { "$it%" } ?: unknown
            val clockText = clock?.let { "${(it.hz / 1_000_000.0).roundToInt()} MHz" }
            return if (clockText == null) loadText else "$loadText, $clockText"
        }
        contentDescription = "CPU ${label(sample.cpu, sample.cpuClock)} · GPU ${label(sample.gpu, sample.gpuClock)}"
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val size = minOf(width, height).toFloat()
        val x = width * 0.5f
        val y = height * 0.5f
        val radius = size * 0.40f
        ring.set(x - radius, y - radius, x + radius, y + radius)
        paint.color = tint
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = size * 0.082f
        arc(canvas, 193f, false, sample.cpu)
        arc(canvas, 13f, true, sample.gpu)
        paint.strokeWidth = size * 0.057f
        frequency(canvas, x, y - size * 0.11f, size, sample.cpuClock?.relative)
        frequency(canvas, x, y + size * 0.11f, size, sample.gpuClock?.relative)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibilityChanged()
    }

    private fun arc(canvas: Canvas, start: Float, reversed: Boolean, percent: Int?) {
        val sweep = 154f
        paint.alpha = Color.alpha(tint) * (if (percent == null) 18 else 30) / 100
        // An unavailable sensor shows a gap at the midpoint, distinguishable from an idle arc.
        if (percent == null) {
            canvas.drawArc(ring, start, 56f, false, paint)
            canvas.drawArc(ring, start + 98f, 56f, false, paint)
            return
        }
        canvas.drawArc(ring, start, sweep, false, paint)
        if (percent == 0) return
        paint.alpha = Color.alpha(tint)
        val drawn = sweep * percent / 100f
        canvas.drawArc(ring, if (reversed) start + sweep - drawn else start, drawn, false, paint)
    }

    private fun frequency(canvas: Canvas, x: Float, y: Float, size: Float, relative: Float?) {
        if (relative == null) return
        val left = x - size * 0.21f
        val right = x + size * 0.21f
        paint.alpha = Color.alpha(tint) * 24 / 100
        canvas.drawLine(left, y, right, y, paint)
        paint.alpha = Color.alpha(tint) * 83 / 100
        canvas.drawLine(left, y, left + (right - left) * relative, y, paint)
    }
}
