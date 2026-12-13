package com.shilapi.xcertplay

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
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
class AutoConnectTriggerTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        AutoConnectTriggerState.resetForTest()
        CarPlayBackgroundSession.clear()
        DiPlayPreferences.saveAutoConnect(context, true)
        DiPlayPreferences.saveManualDisconnectPausedUntil(context, 0L)
        AirPlayPersistence.saveSilentBackgroundConnect(context, false)
        AirPlayPersistence.saveAutoStartOnBoot(context, false)
        context.getSharedPreferences("diplay_startup_diagnostics", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        AutoConnectTriggerState.resetForTest()
        CarPlayBackgroundSession.clear()
    }

    @Test
    fun skipsWhenAutoConnectDisabled() {
        DiPlayPreferences.saveAutoConnect(context, false)
        var launched = false
        val ok = AutoConnectTriggerReceiver.handleWakeTrigger(
            context = context,
            source = "bt-acl-connected",
            nowWallMs = 100_000L,
            launchAction = { _, _ -> launched = true },
        )
        assertFalse(ok)
        assertFalse(launched)
    }

    @Test
    fun respectsManualDisconnectPauseUntilDeadline() {
        DiPlayPreferences.saveManualDisconnectPausedUntil(context, 200_000L)
        var launched = false
        assertFalse(
            AutoConnectTriggerReceiver.handleWakeTrigger(
                context = context,
                source = "bt-acl-connected",
                nowWallMs = 150_000L,
                launchAction = { _, _ -> launched = true },
            ),
        )
        assertFalse(launched)

        assertTrue(
            AutoConnectTriggerReceiver.handleWakeTrigger(
                context = context,
                source = "bt-acl-connected",
                nowWallMs = 200_000L,
                launchAction = { _, _ -> launched = true },
            ),
        )
        assertTrue(launched)
    }

    @Test
    fun debouncesRapidRepeatTriggersAndPropagatesSilentFlag() {
        AirPlayPersistence.saveSilentBackgroundConnect(context, true)
        val silentFlags = mutableListOf<Boolean>()
        assertTrue(
            AutoConnectTriggerReceiver.handleWakeTrigger(
                context = context,
                source = "bt-acl-connected",
                nowWallMs = 50_000L,
                launchAction = { _, silent -> silentFlags += silent },
            ),
        )
        assertFalse(
            AutoConnectTriggerReceiver.handleWakeTrigger(
                context = context,
                source = "screen-on",
                nowWallMs = 55_000L,
                launchAction = { _, silent -> silentFlags += silent },
            ),
        )
        assertTrue(
            AutoConnectTriggerReceiver.handleWakeTrigger(
                context = context,
                source = "screen-on",
                nowWallMs = 60_000L,
                launchAction = { _, silent -> silentFlags += silent },
            ),
        )
        assertEquals(listOf(true, true), silentFlags)
    }

    @Test
    fun bluetoothAdapterStateOnWakesOnlyWhenBootAutoStartEnabledAndNotForeground() {
        val receiver = AutoConnectTriggerReceiver()
        val intent = Intent(BluetoothAdapter.ACTION_STATE_CHANGED)
            .putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_ON)

        // With autoStartOnBoot disabled, BT STATE_ON does not launch.
        val beforeGen = AutoConnectTriggerState.btWakeGeneration.get()
        receiver.onReceive(context, intent)
        assertEquals(beforeGen, AutoConnectTriggerState.btWakeGeneration.get())

        // With autoStartOnBoot enabled, BT STATE_ON bumps wake generation and triggers wake unless UI is foreground.
        AirPlayPersistence.saveAutoStartOnBoot(context, true)
        AutoConnectTriggerState.legacyHomeVisible = true
        var launched = false
        assertFalse(
            AutoConnectTriggerReceiver.handleWakeTrigger(
                context = context,
                source = "bt-adapter-on",
                nowWallMs = 100_000L,
                launchAction = { _, _ -> launched = true },
            ),
        )
        assertFalse(launched)

        AutoConnectTriggerState.legacyHomeVisible = false
        assertTrue(
            AutoConnectTriggerReceiver.handleWakeTrigger(
                context = context,
                source = "bt-adapter-on",
                nowWallMs = 100_000L,
                launchAction = { _, _ -> launched = true },
            ),
        )
        assertTrue(launched)
    }
}
