package com.coloros16.liquidglass.hook

/** A bounded run of lower-resolution captures on the regular serial capture lane. */
internal class CaptureStartup {
    data class Frame(val generation: Long, val number: Int)

    private var generation = 0L
    private var revealedAt = -500L
    private var deadline = 0L
    private var frames = 0
    private var boostRequested = false

    // Different callbacks for the same opening often land within two frames.
    @Synchronized fun reveal(now: Long) {
        if (now - revealedAt < 48L) return
        revealedAt = now
        deadline = now + START_DEADLINE_MS
        generation++
        frames = 0
        boostRequested = false
    }

    @Synchronized fun pending(now: Long): Boolean = now < deadline && frames < MAX_PREVIEWS

    @Synchronized fun claimBoost(now: Long): Boolean {
        if (boostRequested || !pending(now)) return false
        boostRequested = true
        return true
    }

    @Synchronized fun take(now: Long): Frame? {
        if (!pending(now)) return null
        if (frames == 0) deadline = minOf(deadline, now + BURST_MS)
        frames++
        return Frame(generation, frames)
    }

    @Synchronized fun finishAfterFallback(frame: Frame) {
        if (frame.generation == generation) frames = MAX_PREVIEWS
    }

    @Synchronized fun reset() {
        deadline = 0L
        revealedAt = -500L
    }

    companion object {
        const val MIN_INTERVAL_MS = 16L
        private const val START_DEADLINE_MS = 350L
        private const val BURST_MS = 200L
        private const val MAX_PREVIEWS = 3
        fun previewScale(configuredScale: Float): Float = configuredScale * .5f
    }
}
