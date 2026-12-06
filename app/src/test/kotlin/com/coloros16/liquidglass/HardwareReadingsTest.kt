package com.coloros16.liquidglass

import com.coloros16.liquidglass.hook.HardwareReadings as Hardware
import org.junit.Assert.*
import org.junit.Test

class HardwareReadingsTest {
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
}
