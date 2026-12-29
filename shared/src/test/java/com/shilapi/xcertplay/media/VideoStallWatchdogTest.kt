package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoStallWatchdogTest {
    @Test
    fun triggersRecoveryOnlyAfterSustainedInputWithoutOutputAndRespectsCooldown() {
        val wd = VideoStallWatchdog(
            stallThresholdNs = 3_000_000_000L,
            minInputsForStall = 10,
            recoveryCooldownNs = 5_000_000_000L,
        )
        var t = 1_000_000_000L
        repeat(9) {
            wd.onInputQueued(t)
            t += 100_000_000L
        }
        // Only 9 inputs (< 10) -> must not trigger even after 4 seconds
        assertFalse(wd.checkStalled(t + 4_000_000_000L))

        // 10th input, but elapsed < 3s from first input -> not yet
        wd.onInputQueued(t)
        assertFalse(wd.checkStalled(1_000_000_000L + 2_500_000_000L))

        // Elapsed >= 3s -> triggers once
        val triggerAt = 1_000_000_000L + 3_100_000_000L
        assertTrue(wd.checkStalled(triggerAt))
        assertEquals(1, wd.totalStallRecoveries)

        // Immediately feeding more frames during cooldown -> suppressed
        repeat(12) { wd.onInputQueued(triggerAt + 100_000_000L) }
        assertFalse(wd.checkStalled(triggerAt + 4_000_000_000L))

        // Past cooldown (5s) -> triggers again
        assertTrue(wd.checkStalled(triggerAt + 5_100_000_000L))
        assertEquals(2, wd.totalStallRecoveries)
    }

    @Test
    fun renderingOutputClearsPendingStallCounter() {
        val wd = VideoStallWatchdog(
            stallThresholdNs = 2_000_000_000L,
            minInputsForStall = 5,
            recoveryCooldownNs = 1_000_000_000L,
        )
        repeat(10) { wd.onInputQueued(1_000_000_000L) }
        wd.onOutputRendered()
        assertFalse(wd.checkStalled(10_000_000_000L))
        assertEquals(0, wd.totalStallRecoveries)
    }
}
