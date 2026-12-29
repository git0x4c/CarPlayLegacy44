package com.shilapi.xcertplay

import android.content.res.Configuration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class PhoneSyncedClockTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        PhoneSyncedClock.resetForTest(app)
    }

    @After
    fun tearDown() {
        PhoneSyncedClock.resetForTest(app)
    }

    @Test
    fun calibratedClockAdvancesMonotonicallyAndFixesOfflineNightMode() {
        // Anchor: 2026-12-30 13:00:00 UTC -> 21:00:00 in UTC+8 (night!)
        val anchorUtc = 1_798_635_600_000L
        assertTrue(
            PhoneSyncedClock.updateFromExternal(
                context = app,
                utcEpochMillis = anchorUtc,
                tzOffsetMinutes = 480,
                source = "iap2",
                nowElapsedMs = 10_000L,
                currentBootId = "boot-a",
            ),
        )
        // Simulate offline head unit wall clock stuck in 1970 (08:00), elapsed +5 minutes
        val snap = PhoneSyncedClock.snapshot(
            context = app,
            nowWallMs = 10_000L,
            nowElapsedMs = 310_000L,
            currentBootId = "boot-a",
        )
        assertTrue(snap.calibrated)
        assertTrue(snap.systemClockSuspect)
        assertEquals(anchorUtc + 300_000L, snap.nowUtcMillis)
        assertEquals(21 to 5, snap.localHourMinute())

        // After reboot with a different bootId, previous boot anchor is invalidated
        val afterReboot = PhoneSyncedClock.snapshot(
            context = app,
            nowWallMs = 10_000L,
            nowElapsedMs = 20_000L,
            currentBootId = "boot-b",
        )
        assertFalse(afterReboot.calibrated)
        assertTrue(afterReboot.systemClockSuspect)
    }

    @Test
    fun nightModePolicySupportsCustomStartAndEndWindows() {
        // Custom window: 19:30 -> 07:00
        val start = 19 * 60 + 30
        val end = 7 * 60
        assertFalse(NightModePolicy.isScheduledNight(19, 29, start, end))
        assertTrue(NightModePolicy.isScheduledNight(19, 30, start, end))
        assertTrue(NightModePolicy.isScheduledNight(6, 59, start, end))
        assertFalse(NightModePolicy.isScheduledNight(7, 0, start, end))
        assertEquals(
            true,
            NightModePolicy.resolve(NightModePolicy.AUTO_TIME, Configuration.UI_MODE_NIGHT_NO, 20, 0, start, end),
        )
    }
}
