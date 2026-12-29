package com.shilapi.xcertplay.legacy

/**
 * When the home screen may start another unattended attempt.
 *
 * A manual Disconnect must stay disconnected for a while (the driver asked for it), and the home
 * screen must not hammer the hotspot/Bluetooth stack when the iPhone is simply away. Both rules
 * are time-based, so they are unit tested here instead of only on a car.
 */
internal object AutoConnectPause {
    /** After "Disconnect", automatic starts wait this long. */
    const val MANUAL_PAUSE_MILLIS = 10 * 60_000L

    /** Any wall-clock pause further ahead than this is assumed to be an offline RTC-reset artifact. */
    const val MAX_PLAUSIBLE_PAUSE_MILLIS = 30 * 60_000L

    /** Minimum gap between two unattended attempts while the home screen is visible. */
    const val RETRY_INTERVAL_MILLIS = 30_000L

    /** Two-tier unattended retry intervals: fast retries first, then low-power watch. */
    const val FAST_RETRY_ATTEMPTS = 3
    const val WATCH_RETRY_INTERVAL_MILLIS = 60_000L
    private val FAST_BACKOFF_MS = longArrayOf(5_000L, 10_000L, 20_000L)

    private fun isPausedWall(nowMillis: Long, pausedUntilMillis: Long): Boolean {
        if (pausedUntilMillis <= 0L) return false
        val remaining = pausedUntilMillis - nowMillis
        return remaining in 1L..MAX_PLAUSIBLE_PAUSE_MILLIS
    }

    fun mayRetry(
        nowMillis: Long,
        pausedUntilMillis: Long,
        lastAttemptAtMillis: Long,
        attempts: Int,
        maxAttempts: Int,
    ): Boolean {
        if (isPausedWall(nowMillis, pausedUntilMillis)) return false
        if (attempts >= maxAttempts) return false
        if (lastAttemptAtMillis <= 0L) return true
        val elapsed = nowMillis - lastAttemptAtMillis
        return elapsed < 0L || elapsed >= RETRY_INTERVAL_MILLIS
    }

    /**
     * Two-tier retry policy: fast retries [5s, 10s, 20s] for the first [FAST_RETRY_ATTEMPTS]
     * tries, then a 60s watch tier that only fires when the phone's Bluetooth link is online
     * (or unknown), so away phones never churn the Wi-Fi/RFCOMM stack while arriving phones
     * are picked up without permanently giving up.
     */
    fun mayRetryTwoTier(
        nowMillis: Long,
        pausedUntilMillis: Long,
        lastAttemptAtMillis: Long,
        attempts: Int,
        phoneBluetoothOnline: Boolean? = null,
    ): Boolean {
        if (isPausedWall(nowMillis, pausedUntilMillis)) return false
        if (lastAttemptAtMillis <= 0L) return true
        val elapsed = nowMillis - lastAttemptAtMillis
        if (elapsed < 0L) return true
        return if (attempts < FAST_RETRY_ATTEMPTS) {
            val required = FAST_BACKOFF_MS[(attempts - 1).coerceIn(0, FAST_BACKOFF_MS.lastIndex)]
            elapsed >= required
        } else {
            if (phoneBluetoothOnline == false) return false
            elapsed >= WATCH_RETRY_INTERVAL_MILLIS
        }
    }
}
