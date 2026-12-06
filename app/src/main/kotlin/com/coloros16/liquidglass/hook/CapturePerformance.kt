package com.coloros16.liquidglass.hook

/** Tracks the actual capture lane. An open window alone never renews a performance lease. */
internal class CapturePerformance {
    private var lastSuccess = Long.MIN_VALUE
    private var lastRenewal = Long.MIN_VALUE
    private var epoch = Long.MIN_VALUE

    fun continuous(now: Long, currentEpoch: Long): Boolean =
        currentEpoch == epoch && lastSuccess != Long.MIN_VALUE && now - lastSuccess in 0..260L

    fun success(now: Long, currentEpoch: Long) {
        if (!continuous(now, currentEpoch)) lastRenewal = Long.MIN_VALUE
        epoch = currentEpoch
        lastSuccess = now
    }

    fun claimRenewal(now: Long, currentEpoch: Long): Boolean {
        if (!continuous(now, currentEpoch) ||
            (lastRenewal != Long.MIN_VALUE && now - lastRenewal < 175L)) return false
        lastRenewal = now
        return true
    }
}
