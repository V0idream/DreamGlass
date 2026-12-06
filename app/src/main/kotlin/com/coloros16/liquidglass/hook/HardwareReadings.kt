package com.coloros16.liquidglass.hook

import kotlin.math.roundToInt

internal object HardwareReadings {
    data class CpuTicks(val total: Long, val idle: Long)
    data class Clock(val hz: Long, val maximumHz: Long?) {
        val relative: Float?
            get() = maximumHz?.let { (hz.toDouble() / it).coerceIn(0.0, 1.0).toFloat() }
    }
    data class Reading(val cpu: CpuTicks?, val gpuPercent: Int?, val cpuClock: Clock?, val gpuClock: Clock?) {
        // Keep valid readings from unprivileged nodes. Root only fills inaccessible fields.
        fun fillMissing(other: Reading) = Reading(cpu ?: other.cpu, gpuPercent ?: other.gpuPercent,
            cpuClock?.takeIf { it.maximumHz != null } ?: other.cpuClock ?: cpuClock,
            gpuClock?.takeIf { it.maximumHz != null } ?: other.gpuClock ?: gpuClock)
        val complete: Boolean
            get() = cpu != null && gpuPercent != null &&
                cpuClock?.maximumHz != null && gpuClock?.maximumHz != null
    }

    val empty = Reading(null, null, null, null)
    private val whitespace = Regex("\\s+")
    private val percent = Regex("""^\s*(\d{1,3})(?:\s*%.*)?\s*$""")

    fun parse(lines: String): Reading {
        val values = lines.lineSequence().mapNotNull { line ->
            val end = line.indexOf('=')
            if (end <= 0) null else line.substring(0, end) to line.substring(end + 1)
        }.toMap()
        val gpu = values["gpu_pct"]?.let { percent.matchEntire(it)?.groupValues?.get(1)?.toInt() }
            ?.takeIf { it in 0..100 } ?: values["gpu_busy"]?.let {
            val (busy, total) = numbers(it) ?: return@let null
            if (busy <= total && total > 0) (busy.toDouble() * 100 / total).roundToInt() else null
        } ?: values["gpu_ged"]?.let {
            val readings = it.trim().split(whitespace).map { field -> field.toIntOrNull() }
            if (readings.size == 3 && readings.all { value -> value != null && value in 0..100 }) readings[0] else null
        }
        return Reading(values["cpu"]?.let(::cpuTicks), gpu,
            values["cpu_clock"]?.let { clock(it, 1000) },
            values["gpu_clock"]?.let { clock(it, 1) } ?: values["gpu_clock_fallback"]?.let { clock(it, 1) })
    }

    fun cpuTicks(line: String): CpuTicks? {
        val fields = line.trim().split(whitespace)
        if (fields.firstOrNull() != "cpu" || fields.size < 5) return null
        val times = fields.drop(1).take(8).map { it.toLongOrNull()?.takeIf { ticks -> ticks >= 0 } ?: return null }
        return CpuTicks(times.sum(), times[3] + times.getOrElse(4) { 0L })
    }

    fun cpuPercent(previous: CpuTicks?, current: CpuTicks?): Int? {
        if (previous == null || current == null) return null
        val total = current.total - previous.total
        val idle = current.idle - previous.idle
        if (total <= 0 || idle !in 0..total) return null
        return ((total - idle).toDouble() * 100 / total).roundToInt()
    }

    private fun clock(value: String, unit: Long): Clock? {
        val (now, max) = numbers(value) ?: return null
        if (now <= 0 || now > Long.MAX_VALUE / unit || max > Long.MAX_VALUE / unit) return null
        // Virtual and vendor drivers sometimes expose a sentinel rather than a usable ceiling.
        return Clock(now * unit, max.takeIf { it >= now }?.times(unit))
    }

    private fun numbers(value: String): Pair<Long, Long>? {
        val fields = value.trim().split(whitespace)
        if (fields.size != 2) return null
        val a = fields[0].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val b = fields[1].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        return a to b
    }
}
