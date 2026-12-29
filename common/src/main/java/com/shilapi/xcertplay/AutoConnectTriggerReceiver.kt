package com.shilapi.xcertplay

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.shilapi.xcertplay.legacy.LegacyAutoSetup
import com.shilapi.xcertplay.legacy.LegacyHomeActivity
import java.util.concurrent.atomic.AtomicInteger

/** Process-local wake signals shared between receivers, service, and LegacyHomeActivity. */
internal object AutoConnectTriggerState {
    val btWakeGeneration = AtomicInteger(0)
    @Volatile var lastKnownPhoneBtConnected: Boolean? = null
    @Volatile var legacyHomeVisible: Boolean = false
    @Volatile var hostVisible: Boolean = false
    val isUiForeground: Boolean get() = legacyHomeVisible || hostVisible
    @Volatile private var lastTriggerWallMs = 0L

    @Synchronized
    fun shouldDebounce(nowWallMs: Long, windowMs: Long = 8_000L): Boolean {
        val elapsed = nowWallMs - lastTriggerWallMs
        if (lastTriggerWallMs > 0L && elapsed in 0 until windowMs) return true
        lastTriggerWallMs = nowWallMs
        return false
    }

    internal fun resetForTest() {
        lastTriggerWallMs = 0L
        lastKnownPhoneBtConnected = null
        legacyHomeVisible = false
        hostVisible = false
    }
}

/** Wakes wireless CarPlay on iPhone BT ACL connect, BT adapter power-on (STR/boot), or screen wake. */
class AutoConnectTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != BluetoothDevice.ACTION_ACL_CONNECTED &&
            action != BluetoothDevice.ACTION_ACL_DISCONNECTED &&
            action != BluetoothAdapter.ACTION_STATE_CHANGED &&
            action != Intent.ACTION_SCREEN_ON
        ) {
            return
        }
        val app = context.applicationContext ?: context
        if (action == Intent.ACTION_SCREEN_ON) {
            handleWakeTrigger(app, source = "screen-on")
            return
        }
        if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (state != BluetoothAdapter.STATE_ON || !AirPlayPersistence.loadAutoStartOnBoot(app)) return
            AutoConnectTriggerState.btWakeGeneration.incrementAndGet()
            if (StartupDiagnosticSnapshot.launchedRecently(app, System.currentTimeMillis(), BOOT_DEDUPE_MILLIS)) {
                return
            }
            handleWakeTrigger(app, source = "bt-adapter-on")
            return
        }

        @Suppress("DEPRECATION")
        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
        val address = runCatching { device.address }.getOrNull() ?: return
        val displayName = LegacyAutoSetup.deviceDisplayName(device)
        val matchesIphone = LegacyAutoSetup.matchesIphoneName(device)
        val selectedAddress = DiPlayPreferences.phoneAddress(app)
        val trustedPhones = DiPlayPreferences.trustedPhones(app)

        val matched = when {
            trustedPhones.any { it.address.equals(address, ignoreCase = true) } -> {
                if (action == BluetoothDevice.ACTION_ACL_CONNECTED &&
                    !address.equals(selectedAddress, ignoreCase = true) &&
                    !CarPlayBackgroundSession.hasSession()
                ) {
                    DiPlayPreferences.savePhone(app, address, displayName ?: "iPhone")
                    AutoConnectDiagnostics.record(app, "auto-switched-trusted-iphone")
                }
                true
            }
            selectedAddress != null -> selectedAddress.equals(address, ignoreCase = true)
            matchesIphone -> {
                if (action == BluetoothDevice.ACTION_ACL_CONNECTED) {
                    DiPlayPreferences.savePhone(app, address, displayName ?: "iPhone")
                    AutoConnectDiagnostics.record(app, "auto-selected-on-acl")
                }
                true
            }
            else -> false
        }
        if (!matched) return

        if (action == BluetoothDevice.ACTION_ACL_DISCONNECTED) {
            AutoConnectTriggerState.lastKnownPhoneBtConnected = false
            AutoConnectDiagnostics.record(app, "bt-acl-disconnected")
            return
        }

        AutoConnectTriggerState.lastKnownPhoneBtConnected = true
        AutoConnectTriggerState.btWakeGeneration.incrementAndGet()
        handleWakeTrigger(app, source = "bt-acl-connected")
    }

    companion object {
        private const val BOOT_DEDUPE_MILLIS = 30_000L

        internal fun handleWakeTrigger(
            context: Context,
            source: String,
            nowWallMs: Long = System.currentTimeMillis(),
            launchAction: (Context, Boolean) -> Unit = ::dispatchAutoConnect,
        ): Boolean {
            if (!DiPlayPreferences.autoConnect(context)) return false
            if (CarPlayBackgroundSession.hasSession()) return false
            if (AutoConnectTriggerState.isUiForeground) return false
            if (DiPlayPreferences.isManualDisconnectPaused(context, nowWallMs = nowWallMs)) {
                AutoConnectDiagnostics.record(context, "trigger-paused", source)
                return false
            }
            if (AutoConnectTriggerState.shouldDebounce(nowWallMs)) return false
            AutoConnectDiagnostics.record(context, "trigger-wake", source)
            val silent = AirPlayPersistence.loadSilentBackgroundConnect(context)
            launchAction(context, silent)
            return true
        }

        private fun dispatchAutoConnect(context: Context, silent: Boolean) {
            if (silent) {
                DiPlaySessionService.startSilentConnect(context)
            } else {
                val launch = Intent(context, LegacyHomeActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                }
                runCatching { context.startActivity(launch) }
            }
        }
    }
}
