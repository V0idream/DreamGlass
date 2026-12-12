package com.coloros16.liquidglass

import com.coloros16.liquidglass.hook.GlassRefreshRate
import com.coloros16.liquidglass.hook.NotificationCapturePolicy
import org.junit.Assert.*
import org.junit.Test

class NotificationCapturePolicyTest {
    @Test fun stripLeavesRoomForMotionAndQuantizesMinorGeometryChanges() {
        assertEquals(384, NotificationCapturePolicy.stripHeight(3168, 277, 150))
        assertEquals(384, NotificationCapturePolicy.stripHeight(3168, 285, 150))
        assertEquals(448, NotificationCapturePolicy.stripHeight(3168, 5, 200))
        assertEquals(3168, NotificationCapturePolicy.stripHeight(3168, 1490, 260))
        assertNull(NotificationCapturePolicy.stripHeight(3168, 0, 150))
        assertNull(NotificationCapturePolicy.stripHeight(3168, 240, 0))
    }

    @Test fun sharedScenesRetainTheirCapturePath() {
        assertTrue(NotificationCapturePolicy.isolated(true, false, false, false, false))
        assertFalse(NotificationCapturePolicy.isolated(false, false, false, false, false))
        assertFalse(NotificationCapturePolicy.isolated(true, true, false, false, false))
        assertFalse(NotificationCapturePolicy.isolated(true, false, true, false, false))
        assertFalse(NotificationCapturePolicy.isolated(true, false, false, true, false))
        assertFalse(NotificationCapturePolicy.isolated(true, false, false, false, true))
    }

    @Test fun bannerSamplingDoesNotRaiseTheUserScale() {
        assertEquals(.25f, NotificationCapturePolicy.scale(.25f), 0f)
        assertEquals(.5f, NotificationCapturePolicy.scale(1f), 0f)
    }

    @Test fun dynamicGlassTargets120HzWithoutDelayingNewScenes() {
        assertEquals(120, GlassRefreshRate.TARGET_HZ)
        assertEquals(4_333_333L, GlassRefreshRate.waitNanos(14_000_000L, 10_000_000L, true))
        assertEquals(0L, GlassRefreshRate.waitNanos(18_333_333L, 10_000_000L, true))
        assertEquals(0L, GlassRefreshRate.waitNanos(14_000_000L, 10_000_000L, false))
    }
}
