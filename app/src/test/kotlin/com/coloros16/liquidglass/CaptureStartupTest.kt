package com.coloros16.liquidglass

import com.coloros16.liquidglass.hook.CaptureStartup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureStartupTest {
    @Test fun usesUpToThreePreviewsBeforeReturningToConfiguredQuality() {
        val startup = CaptureStartup()
        assertNull(startup.take(999L))
        startup.reveal(1_000L)
        assertTrue(startup.pending(1_016L))
        assertEquals(1, startup.take(1_016L)?.number)
        assertEquals(2, startup.take(1_056L)?.number)
        assertEquals(3, startup.take(1_098L)?.number)
        assertNull(startup.take(1_100L))
        startup.reveal(1_500L)
        assertEquals(1, startup.take(1_520L)?.number)
    }

    @Test fun lateOrScreenOffCaptureDoesNotReusePreviousReveal() {
        val startup = CaptureStartup()
        startup.reveal(1_000L)
        assertNull(startup.take(1_350L))
        startup.reveal(2_000L)
        startup.reset()
        assertNull(startup.take(2_001L))
    }

    @Test fun slowStartsUseTimeLimitAndCoalesceNearbyRevealCallbacks() {
        val startup = CaptureStartup()
        startup.reveal(1_000L)
        assertTrue(startup.claimBoost(1_001L))
        assertEquals(1, startup.take(1_016L)?.number)
        startup.reveal(1_034L)
        assertFalse(startup.claimBoost(1_035L))
        assertEquals(2, startup.take(1_160L)?.number)
        assertNull(startup.take(1_217L))
    }

    @Test fun fullQualityFallbackEndsOnlyItsOwnBurst() {
        val startup = CaptureStartup()
        startup.reveal(1_000L)
        val oldFrame = checkNotNull(startup.take(1_001L))
        startup.reveal(1_060L)
        startup.finishAfterFallback(oldFrame)
        val newFrame = checkNotNull(startup.take(1_061L))
        startup.finishAfterFallback(newFrame)
        assertNull(startup.take(1_070L))
    }

    @Test fun previewHalvesEachDimensionEvenAtLowestConfiguredScale() {
        assertEquals(.125f, CaptureStartup.previewScale(.25f), 0f)
        assertEquals(.25f, CaptureStartup.previewScale(.5f), 0f)
        assertEquals(.5f, CaptureStartup.previewScale(1f), 0f)
    }
}
