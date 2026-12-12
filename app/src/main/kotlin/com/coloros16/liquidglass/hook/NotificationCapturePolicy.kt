package com.coloros16.liquidglass.hook

internal object NotificationCapturePolicy {
    fun isolated(notification: Boolean, shade: Boolean, cloud: Boolean, menu: Boolean, island: Boolean): Boolean =
        notification && !shade && !cloud && !menu && !island

    /** Anchor to the screen top so the crop remains usable during entrance and side swipes. */
    fun stripHeight(screenHeight: Int, bottom: Int, height: Int): Int? {
        if (bottom <= 0 || height <= 0 || screenHeight <= 0) return null
        val padded = maxOf(bottom.toLong() + height / 2, height.toLong() * 2)
        val rounded = ((padded + 63) / 64) * 64
        return if (rounded < screenHeight / 2) rounded.toInt() else screenHeight
    }

    fun scale(configured: Float): Float = configured.coerceAtMost(.5f)

}
