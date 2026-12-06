package com.coloros16.liquidglass.hook

/** Capture admission is based on visible consumers, never foreground app/page changes. */
object CaptureDemandPolicy {
    fun allowed(interactive: Boolean, locked: Boolean, shade: Boolean, headsUp: Boolean,
                cloud: Boolean, banner: Boolean, menu: Boolean, island: Boolean = false): Boolean =
        interactive && !locked && (shade || headsUp || cloud || banner || menu || island)

    fun continuous(immediate: Boolean): Boolean = immediate
    fun minimumIntervalMs(immediate: Boolean): Long = if (immediate) 66L else 100L
    fun due(now: Long, previous: Long, immediate: Boolean): Boolean =
        previous == 0L || now - previous >= minimumIntervalMs(immediate)

    /** One admission deadline for the serial capture lane, rather than two independent gates. */
    fun waitMs(now: Long, previous: Long, interval: Long): Long =
        if(previous == 0L)0L else (interval-(now-previous).coerceAtLeast(0L)).coerceAtLeast(0L)

    /** Leave time for composition between expensive captures. An old scene must not delay a new one. */
    fun pacedWaitMs(now: Long, previous: Long, interval: Long, captureCost: Long, sameScene: Boolean): Long {
        if (!sameScene) return 0L
        val budget = captureCost.coerceIn(0L, 80L)
        val pacedInterval = maxOf(interval, budget + budget / 2)
        return waitMs(now, previous, pacedInterval)
    }
}
