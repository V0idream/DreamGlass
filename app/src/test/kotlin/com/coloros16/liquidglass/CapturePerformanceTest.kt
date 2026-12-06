package com.coloros16.liquidglass

import com.coloros16.liquidglass.hook.CapturePerformance
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapturePerformanceTest {
    @Test fun leasesRenewOnlyWhenCapturesContinue() {
        val performance = CapturePerformance()
        assertFalse(performance.claimRenewal(100, 1))
        performance.success(100, 1)
        assertTrue(performance.claimRenewal(150, 1))
        performance.success(162, 1)
        assertFalse(performance.claimRenewal(300, 1))
        assertTrue(performance.claimRenewal(325, 1))
        assertFalse(performance.claimRenewal(423, 1))
    }

    @Test fun newEpochAndIdleGapsRetireThePreviousWindow() {
        val performance = CapturePerformance()
        performance.success(100, 2)
        assertTrue(performance.claimRenewal(108, 2))
        assertFalse(performance.continuous(110, 3))
        performance.success(115, 3)
        assertTrue(performance.claimRenewal(120, 3))
        assertFalse(performance.continuous(400, 3))
        performance.success(402, 3)
        assertTrue(performance.claimRenewal(410, 3))
    }
}
