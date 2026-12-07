package com.coloros16.liquidglass.hook

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.util.Locale
import kotlin.math.roundToInt

internal class HardwareLoadView(context: Context, private val visibilityChanged: () -> Unit) : View(context) {
    data class Sample(
        val cpu: Int?, val gpu: Int?,
        val cpuClock: HardwareReadings.Clock?, val gpuClock: HardwareReadings.Clock?,
        val batteryPower: HardwareReadings.BatteryPower?,
        val batteryPercent: Int?,
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val ring = RectF()
    private val batteryRing = RectF()
    private val warningColor = Color.rgb(255, 59, 65)
    private var sample = Sample(null, null, null, null, null, null)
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
        val locale = resources.configuration.locales[0] ?: Locale.getDefault()
        val chinese = locale.language == "zh"
        val unknown = if (chinese) "不可用" else "unavailable"
        fun label(load: Int?, clock: HardwareReadings.Clock?): String {
            val loadText = load?.let { "$it%" } ?: unknown
            val clockText = clock?.let { "${(it.hz / 1_000_000.0).roundToInt()} MHz" }
            return if (clockText == null) loadText else "$loadText, $clockText"
        }
        val powerLabel = if (chinese) "电池功率" else "Battery power"
        val levelLabel = if (chinese) "剩余电量" else "Battery level"
        val powerText = sample.batteryPower?.let { String.format(locale, "%.1f W", it.watts) } ?: unknown
        val levelText = sample.batteryPercent?.let { "$it%" } ?: unknown
        contentDescription = "CPU ${label(sample.cpu, sample.cpuClock)} · " +
            "GPU ${label(sample.gpu, sample.gpuClock)} · $powerLabel $powerText · $levelLabel $levelText"
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val size = minOf(width, height).toFloat()
        val x = width * 0.5f
        val y = height * 0.5f
        paint.style = Paint.Style.STROKE
        drawBatteryRing(canvas, x, y, size)

        val radius = size * 0.34f
        ring.set(x - radius, y - radius, x + radius, y + radius)
        paint.color = tint
        paint.strokeWidth = size * 0.069f
        arc(canvas, 193f, false, sample.cpu)
        arc(canvas, 13f, true, sample.gpu)
        paint.strokeWidth = size * 0.048f
        meter(canvas, x, y - size * 0.086f, size, sample.cpuClock?.relative)
        val battery = sample.batteryPower
        val powerColor = if (battery?.high == true) warningColor else tint
        meter(canvas, x, y, size, battery?.fraction, powerColor, showMissing = true)
        meter(canvas, x, y + size * 0.086f, size, sample.gpuClock?.relative)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibilityChanged()
    }

    private fun drawBatteryRing(canvas: Canvas, x: Float, y: Float, size: Float) {
        val percent = sample.batteryPercent ?: return
        val radius = size * 0.46f
        batteryRing.set(x - radius, y - radius, x + radius, y + radius)
        paint.strokeWidth = size * 0.05f
        paint.color = if (percent <= 20) warningColor else tint
        paint.alpha = Color.alpha(tint) * 25 / 100
        canvas.drawCircle(x, y, radius, paint)
        paint.alpha = Color.alpha(tint)
        // The empty arc grows counterclockwise from twelve o'clock as the battery drains.
        val sweep = percent * 3.6f
        if (percent == 100) canvas.drawCircle(x, y, radius, paint)
        else if (percent > 0) canvas.drawArc(batteryRing, -90f - (360f - sweep), -sweep, false, paint)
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

    private fun meter(canvas: Canvas, x: Float, y: Float, size: Float, fraction: Float?,
                      fill: Int = tint, showMissing: Boolean = false) {
        val left = x - size * 0.18f
        val right = x + size * 0.18f
        paint.color = tint
        paint.alpha = Color.alpha(tint) * 24 / 100
        if (fraction == null) {
            if (showMissing) {
                canvas.drawLine(left, y, x - size * 0.045f, y, paint)
                canvas.drawLine(x + size * 0.045f, y, right, y, paint)
            }
            return
        }
        canvas.drawLine(left, y, right, y, paint)
        if (fraction <= 0f) return
        paint.color = fill
        paint.alpha = if (fill == tint) Color.alpha(tint) * 83 / 100 else Color.alpha(tint)
        canvas.drawLine(left, y, left + (right - left) * fraction, y, paint)
    }
}
