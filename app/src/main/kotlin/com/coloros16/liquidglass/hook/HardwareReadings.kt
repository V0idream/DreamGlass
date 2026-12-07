package com.coloros16.liquidglass.hook

import kotlin.math.abs
import kotlin.math.roundToInt

internal object HardwareReadings {
    data class CpuTicks(val total: Long, val idle: Long)
    data class BatteryPower(val watts: Double) {
        val fraction: Float get() = (watts / 5.0).coerceIn(0.0, 1.0).toFloat()
        val high: Boolean get() = watts > 10.0

        fun calibrated(doublePower: Boolean): BatteryPower = if (doublePower) BatteryPower(watts * 2) else this
    }
    enum class CurrentUnit(val microampsPerUnit: Int) {
        MICROAMPS(1),
        MILLIAMPS(1_000),
    }

    fun primaryBatteryCurrentUnit(model: String, device: String): CurrentUnit =
        // Both BatteryManager and the OPlus primary gauge report mA on the inspected PJZ110 firmware.
        if (model == "PJZ110" && device == "OP5D0DL1") CurrentUnit.MILLIAMPS else CurrentUnit.MICROAMPS

    data class BatteryReading(val power: BatteryPower? = null, val percent: Int? = null) {
        val needsFallback: Boolean get() = power == null || power.watts == 0.0 || percent == null

        fun fillMissing(other: BatteryReading): BatteryReading {
            // Some devices return 0 through the framework while their fuel gauge has a live value.
            val availablePower = power?.takeIf { it.watts > 0.0 } ?: other.power ?: power
            return BatteryReading(availablePower, percent ?: other.percent)
        }
    }

    fun batteryPower(current: Int, voltageMicrovolts: Long, unit: CurrentUnit = CurrentUnit.MICROAMPS): BatteryPower? {
        if (current == Int.MIN_VALUE || voltageMicrovolts !in 1_000_000L..20_000_000L) return null
        // Gauge magnitude shows power at the battery in either direction.
        val microamps = abs(current.toLong()) * unit.microampsPerUnit
        return BatteryPower(microamps.toDouble() * voltageMicrovolts / 1_000_000_000_000.0)
    }

    fun batteryPercent(level: Int, scale: Int): Int? {
        if (scale <= 0 || level !in 0..scale) return null
        return ((level * 100L + scale / 2) / scale).toInt()
    }

    data class Clock(val hz: Long, val maximumHz: Long?) {
        val relative: Float?
            get() = maximumHz?.let { (hz.toDouble() / it).coerceIn(0.0, 1.0).toFloat() }

        fun withMaximumFrom(other: Clock?): Clock {
            if (maximumHz != null) return this
            val fallback = other?.maximumHz?.takeIf { it >= hz } ?: return this
            return copy(maximumHz = fallback)
        }
    }
    data class Reading(val cpu: CpuTicks?, val gpuPercent: Int?, val cpuClock: Clock?, val gpuClock: Clock?,
                       val battery: BatteryReading = BatteryReading()) {
        // Keep valid readings from unprivileged nodes. Root only fills inaccessible fields.
        fun fillMissing(other: Reading) = Reading(cpu ?: other.cpu, gpuPercent ?: other.gpuPercent,
            cpuClock?.withMaximumFrom(other.cpuClock) ?: other.cpuClock,
            gpuClock?.withMaximumFrom(other.gpuClock) ?: other.gpuClock,
            battery.fillMissing(other.battery))
        val complete: Boolean
            get() = cpu != null && gpuPercent != null &&
                cpuClock?.maximumHz != null && gpuClock?.maximumHz != null
    }

    val empty = Reading(null, null, null, null)
    private val whitespace = Regex("\\s+")
    private val percent = Regex("""^\s*(\d{1,3})\s*%?\s*$""")

    class RecentValue<T> {
        private var value: T? = null
        private var time = -1L

        fun record(value: T?, sampledAt: Long) {
            if (value == null || sampledAt <= time) return
            this.value = value
            time = sampledAt
        }

        fun get(now: Long): T? = value?.takeIf { now - time in 0 until 3_000L }

        fun clear() {
            value = null
            time = -1L
        }
    }

    fun parse(lines: String, primaryCurrentUnit: CurrentUnit = CurrentUnit.MICROAMPS): Reading {
        val values = lines.lineSequence().mapNotNull { line ->
            val end = line.indexOf('=')
            if (end <= 0) null else line.substring(0, end) to line.substring(end + 1)
        }.groupBy({ it.first }, { it.second })
        val gpu = values["gpu_pct"]?.firstNotNullOfOrNull(::gpuPercent)
            ?: values["gpu_busy"]?.firstNotNullOfOrNull { value ->
                val (busy, total) = numbers(value) ?: return@firstNotNullOfOrNull null
                if (busy <= total && total > 0) (busy.toDouble() * 100 / total).roundToInt() else null
            } ?: values["gpu_ged"]?.firstNotNullOfOrNull { value ->
                val fields = value.trim().split(whitespace).map(String::toIntOrNull)
                fields.firstOrNull()?.takeIf { fields.size == 3 && fields.all { it != null && it in 0..100 } }
            } ?: values["gpu_devfreq_pct"]?.firstNotNullOfOrNull(::gpuPercent)
        val gpuClocks = values["gpu_clock"].orEmpty().mapNotNull { clock(it, 1) }
        val batteryPowers = values["battery_power"].orEmpty().mapNotNull { batteryPower(it, primaryCurrentUnit) } +
            values["bms_power"].orEmpty().mapNotNull { batteryPower(it, CurrentUnit.MICROAMPS) }
        val battery = BatteryReading(
            batteryPowers.firstOrNull { it.watts > 0.0 } ?: batteryPowers.firstOrNull(),
            values["battery_level"]?.firstNotNullOfOrNull { it.trim().toIntOrNull()?.takeIf { level -> level in 0..100 } },
        )
        return Reading(values["cpu"]?.firstNotNullOfOrNull(::cpuTicks), gpu,
            values["cpu_clock"]?.firstNotNullOfOrNull { clock(it, 1000) },
            gpuClocks.firstOrNull { it.maximumHz != null } ?: gpuClocks.firstOrNull(), battery)
    }

    private fun batteryPower(value: String, unit: CurrentUnit): BatteryPower? {
        val fields = value.trim().split(whitespace)
        if (fields.size != 2) return null
        val current = fields[0].toIntOrNull() ?: return null
        val voltage = fields[1].toLongOrNull() ?: return null
        return batteryPower(current, voltage, unit)
    }

    private fun gpuPercent(value: String): Int? =
        percent.matchEntire(value)?.groupValues?.get(1)?.toInt()?.takeIf { it in 0..100 }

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
