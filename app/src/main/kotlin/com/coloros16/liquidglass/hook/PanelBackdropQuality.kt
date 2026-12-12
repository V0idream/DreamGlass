package com.coloros16.liquidglass.hook

/** Track a lightweight sample on the capture lane, upgrading a stable scene once. */
internal class PanelBackdropQuality {
    enum class Action { PUBLISH, KEEP, SHARPEN }

    private var epoch = Long.MIN_VALUE
    private var scale = 0f
    private var fingerprint = 0
    private var stableSince = 0L
    private var sharp = false

    fun observe(scene: Long, configuredScale: Float, hash: Int, now: Long): Action {
        if (epoch != scene || scale != configuredScale || hash == 0 || hash != fingerprint) {
            epoch = scene
            scale = configuredScale
            fingerprint = hash
            stableSince = now
            sharp = false
            return Action.PUBLISH
        }
        return if (!sharp && now - stableSince >= SHARPEN_AFTER_MS) Action.SHARPEN else Action.KEEP
    }

    fun finishSharpen(now: Long, succeeded: Boolean) {
        sharp = succeeded
        if (!succeeded) stableSince = now
    }

    fun reset() {
        epoch = Long.MIN_VALUE
    }

    companion object {
        const val SAMPLE_SCALE = .25f
        private const val SHARPEN_AFTER_MS = 160L
    }
}
