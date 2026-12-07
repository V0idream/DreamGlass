package com.coloros16.liquidglass

import com.coloros16.liquidglass.hook.HardwareReadings as Hardware
import org.junit.Assert.*
import org.junit.Test

class HardwareReadingsTest {
    @Test fun calibrationDoublesOnceAndDrivesTheGaugeThresholds() {
        val raw = Hardware.BatteryPower(5.4)
        assertEquals(5.4, raw.calibrated(false).watts, 0.000001)
        assertEquals(10.8, raw.calibrated(true).watts, 0.000001)
        assertFalse(raw.high)
        assertTrue(raw.calibrated(true).high)
        assertEquals(1f, Hardware.BatteryPower(2.5).calibrated(true).fraction, 0f)
    }

    @Test fun batteryPowerScalesToFiveWattsAndTurnsRedAboveTen() {
        val partial = Hardware.batteryPower(-625_000, 4_000_000)!!
        val full = Hardware.batteryPower(-1_250_000, 4_000_000)!!
        val tenWatts = Hardware.batteryPower(-2_500_000, 4_000_000)!!
        val high = Hardware.batteryPower(-2_500_001, 4_000_000)!!

        assertEquals(2.5, partial.watts, 0.000001)
        assertEquals(0.5f, partial.fraction, 0f)
        assertEquals(1f, full.fraction, 0f)
        assertEquals(1f, tenWatts.fraction, 0f)
        assertFalse(tenWatts.high)
        assertEquals(1f, high.fraction, 0f)
        assertTrue(high.high)
    }

    @Test fun batteryPowerUsesBothCurrentDirectionsAndRejectsMissingData() {
        assertEquals(8.0, Hardware.batteryPower(2_000_000, 4_000_000)!!.watts, 0.0)
        assertEquals(8.0, Hardware.batteryPower(-2_000_000, 4_000_000)!!.watts, 0.0)
        assertEquals(0.0, Hardware.batteryPower(0, 4_000_000)!!.watts, 0.0)
        assertNull(Hardware.batteryPower(Int.MIN_VALUE, 4_000_000))
        assertNull(Hardware.batteryPower(-625_000, 0))
    }

    @Test fun batterySysfsFillsMissingAndZeroFrameworkValues() {
        val sysfs = Hardware.parse("""
            battery_level=unknown
            battery_level=18
            battery_power=0 4000000
            battery_power=-1000000 0
            bms_power=-800000 4250000
        """.trimIndent()).battery
        val framework = Hardware.BatteryReading(Hardware.BatteryPower(0.0), 20)
        assertTrue(framework.needsFallback)
        assertEquals(18, sysfs.percent)
        assertEquals(3.4, sysfs.power!!.watts, 0.000001)
        assertEquals(Hardware.BatteryReading(sysfs.power, 20), framework.fillMissing(sysfs))
        assertEquals(framework, framework.fillMissing(Hardware.BatteryReading()))
    }

    @Test fun pjz110CurrentIsNormalizedInBothSourcesWithoutRescalingStandardUnits() {
        val vendorUnit = Hardware.primaryBatteryCurrentUnit("PJZ110", "OP5D0DL1")
        val standardUnit = Hardware.primaryBatteryCurrentUnit("other", "other")
        assertEquals(0.51135, Hardware.batteryPower(-150, 3_409_000, vendorUnit)!!.watts, 0.000001)
        assertEquals(0.51135, Hardware.parse("battery_power=-150 3409000", vendorUnit).battery.power!!.watts, 0.000001)
        assertEquals(0.51135, Hardware.parse("bms_power=-150000 3409000", vendorUnit).battery.power!!.watts, 0.000001)
        assertEquals(0.51135, Hardware.batteryPower(-150_000, 3_409_000, standardUnit)!!.watts, 0.000001)
    }

    @Test fun batteryPercentUsesTheFrameworkScale() {
        assertEquals(20, Hardware.batteryPercent(51, 255))
        assertEquals(0, Hardware.batteryPercent(0, 255))
        assertEquals(100, Hardware.batteryPercent(255, 255))
        assertNull(Hardware.batteryPercent(-1, 255))
        assertNull(Hardware.batteryPercent(256, 255))
        assertNull(Hardware.batteryPercent(0, 0))
    }

    @Test fun cpuUsesIntervalDeltasAndDoesNotCountGuestTwice() {
        val first = Hardware.cpuTicks("cpu  20 0 10 60 10 0 0 0 5 0")
        val second = Hardware.cpuTicks("cpu  30 0 15 80 15 0 0 0 10 0")
        assertEquals(38, Hardware.cpuPercent(first, second))
        assertNull(Hardware.cpuPercent(second, first))
        assertNull(Hardware.cpuPercent(first, first))
        assertNull(Hardware.cpuTicks("cpu0 20 0 10 60"))
    }

    @Test fun gpuAcceptsPercentageKgslWindowAndMtkLoading() {
        assertEquals(0, Hardware.parse("gpu_pct=0 %").gpuPercent)
        assertEquals(80, Hardware.parse("gpu_busy=2000 2500").gpuPercent)
        assertEquals(43, Hardware.parse("gpu_ged=43 5 52").gpuPercent)
        assertNull(Hardware.parse("gpu_busy=0 0\ngpu_ged=150 5 20").gpuPercent)
        assertNull(Hardware.parse("gpu_pct=140").gpuPercent)
    }

    @Test fun rootOnlyFillsMissingSensorsAndClocksUseCorrectUnits() {
        val local = Hardware.parse("gpu_pct=7\ncpu_clock=1800000 3000000")
        val privileged = Hardware.parse("cpu=cpu 1 2 3 4\ngpu_pct=91\ngpu_clock=720000000 900000000")
        val combined = local.fillMissing(privileged)
        assertTrue(combined.complete)
        assertEquals(7, combined.gpuPercent)
        assertEquals(1_800_000_000L, combined.cpuClock!!.hz)
        assertEquals(0.6f, combined.cpuClock.relative!!, 0.0001f)
        assertEquals(0.8f, combined.gpuClock!!.relative!!, 0.0001f)
        assertNull(Hardware.parse("gpu_clock=200000000 0").gpuClock!!.relative)
        assertNull(Hardware.parse("cpu_clock=4534999 2").cpuClock!!.relative)
    }

    @Test fun invalidGpuNodesDoNotHideLaterValidCandidates() {
        val reading = Hardware.parse("""
            gpu_pct=unavailable
            gpu_busy=0 0
            gpu_ged=-1 0 0
            gpu_devfreq_pct=garbage %
            gpu_devfreq_pct=58%
            gpu_clock=250000000 0
            gpu_clock=400000000 800000000
            gpu_clock=offline 0
        """.trimIndent())
        assertEquals(58, reading.gpuPercent)
        assertEquals(Hardware.Clock(400_000_000, 800_000_000), reading.gpuClock)
    }

    @Test fun rootClockCeilingKeepsTheNewerLocalFrequency() {
        val local = Hardware.parse("gpu_clock=450000000 0")
        val root = Hardware.parse("gpu_clock=300000000 900000000")
        assertEquals(Hardware.Clock(450_000_000, 900_000_000), local.fillMissing(root).gpuClock)
    }

    @Test fun aRepeatedRootSnapshotCannotExtendTheHoldTime() {
        val load = Hardware.RecentValue<Int>()
        load.record(83, 1000L)
        load.record(null, 2000L)
        load.record(20, 900L)
        load.record(83, 1000L)
        assertEquals(83, load.get(3999L))
        assertNull(load.get(4000L))
        load.record(0, 4000L)
        assertEquals(0, load.get(4000L))
        load.clear()
        assertNull(load.get(4000L))
    }
}
