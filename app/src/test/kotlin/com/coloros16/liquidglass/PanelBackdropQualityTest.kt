package com.coloros16.liquidglass

import com.coloros16.liquidglass.hook.PanelBackdropQuality
import com.coloros16.liquidglass.hook.PanelBackdropQuality.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelBackdropQualityTest {
    @Test fun stableBackgroundSharpensOnceAndKeepsThatFrameUntilContentChanges() {
        val quality = PanelBackdropQuality()
        assertEquals(Action.PUBLISH, quality.observe(7, 1f, 17, 0))
        assertEquals(Action.KEEP, quality.observe(7, 1f, 17, 159))
        assertEquals(Action.SHARPEN, quality.observe(7, 1f, 17, 160))
        quality.finishSharpen(180, true)
        assertEquals(Action.KEEP, quality.observe(7, 1f, 17, 250))
        assertEquals(Action.PUBLISH, quality.observe(7, 1f, 18, 260))
        assertEquals(Action.PUBLISH, quality.observe(8, 1f, 18, 400))
    }

    @Test fun failedSharpenWaitsAndScaleChangeStartsANewSample() {
        val quality = PanelBackdropQuality()
        assertEquals(Action.PUBLISH, quality.observe(7, 1f, 17, 0))
        assertEquals(Action.SHARPEN, quality.observe(7, 1f, 17, 160))
        quality.finishSharpen(180, false)
        assertEquals(Action.KEEP, quality.observe(7, 1f, 17, 200))
        assertEquals(Action.PUBLISH, quality.observe(7, .5f, 17, 220))
    }
}
