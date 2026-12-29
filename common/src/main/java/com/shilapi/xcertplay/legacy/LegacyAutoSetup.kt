package com.shilapi.xcertplay.legacy

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.AutoConnectDiagnostics
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.compat.systemService
import com.shilapi.xcertplay.network.CarHotspotReadResult
import com.shilapi.xcertplay.network.CarHotspotTools
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotValidation
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode

/**
 * Zero-configuration helpers for legacy Android 4.3/4.4 head units:
 * - Auto-selects an unambiguous paired/connected iPhone when none is chosen yet.
 * - Silently reads and saves the car hotspot configuration when missing.
 * - Self-heals saved hotspot credentials if the head unit's AP SSID/passphrase changed.
 */
internal object LegacyAutoSetup {
    internal data class BondedCandidate(
        val address: String,
        val displayName: String,
        val matchesIphone: Boolean,
        val connected: Boolean,
    )

    /** Prefers a single connected iPhone; avoids stale disconnected iPhones when another device is active. */
    internal fun selectAutoIphone(candidates: List<BondedCandidate>): BondedCandidate? {
        val iphones = candidates.filter { it.matchesIphone }
        if (iphones.isEmpty()) return null
        val connectedIphones = iphones.filter { it.connected }
        if (connectedIphones.isNotEmpty()) return connectedIphones.singleOrNull()
        if (candidates.any { it.connected }) return null
        return iphones.singleOrNull()
    }

    fun tryAutoSelectSingleIphone(context: Context): String? {
        if (DiPlayPreferences.phoneAddress(context) != null) return null
        val adapter = runCatching {
            context.systemService(BluetoothManager::class.java, "bluetooth")?.adapter
        }.getOrNull() ?: return null
        if (!runCatching { adapter.isEnabled }.getOrDefault(false)) return null
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        val candidates = bonded.mapNotNull { device ->
            val address = runCatching { device.address }.getOrNull() ?: return@mapNotNull null
            val (displayName, matchesIphone) = inspectName(device, address)
            BondedCandidate(
                address = address,
                displayName = displayName ?: "iPhone",
                matchesIphone = matchesIphone,
                connected = isDeviceConnected(device),
            )
        }
        val chosen = selectAutoIphone(candidates) ?: return null
        DiPlayPreferences.savePhone(context, chosen.address, chosen.displayName)
        AutoConnectDiagnostics.record(context, "auto-selected-iphone")
        return chosen.displayName
    }

    fun deviceDisplayName(device: BluetoothDevice): String? =
        inspectName(device, runCatching { device.address }.getOrNull()).first

    fun matchesIphoneName(device: BluetoothDevice): Boolean =
        inspectName(device, null).second

    private fun inspectName(device: BluetoothDevice, address: String?): Pair<String?, Boolean> {
        val rawAlias = readAlias(device)
        val alias = rawAlias?.takeIf { address == null || !it.equals(address, ignoreCase = true) }
        val name = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
        val matches = rawAlias?.contains("iPhone", ignoreCase = true) == true ||
            name?.contains("iPhone", ignoreCase = true) == true
        return (alias ?: name) to matches
    }

    private fun readAlias(device: BluetoothDevice): String? {
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                val method = BluetoothDevice::class.java.getMethod("getAlias")
                (method.invoke(device) as? String)?.takeIf { it.isNotBlank() }
            }.getOrNull()?.let { return it }
        }
        return runCatching {
            val method = BluetoothDevice::class.java.getMethod("getAliasName")
            (method.invoke(device) as? String)?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun tryAutoReadHotspotProfile(context: Context): Boolean {
        if (AirPlayPersistence.loadWirelessHotspotMode(context) != WirelessHotspotMode.MANUAL) return false
        val profileError = ManualHotspotValidation.error(
            AirPlayPersistence.loadManualHotspotSsid(context),
            AirPlayPersistence.loadManualHotspotPassphrase(context),
        )
        if (profileError == null) return false
        return refreshHotspotProfile(context, reason = "auto-read-hotspot")
    }

    /** Re-reads the head unit's current AP configuration and updates prefs if it changed. */
    fun trySelfHealHotspotProfile(context: Context): Boolean {
        if (AirPlayPersistence.loadWirelessHotspotMode(context) != WirelessHotspotMode.MANUAL) return false
        return refreshHotspotProfile(context, reason = "self-heal-hotspot")
    }

    private fun refreshHotspotProfile(context: Context, reason: String): Boolean {
        val result = runCatching { CarHotspotTools.read(context.applicationContext) }.getOrNull()
        val cfg = (result as? CarHotspotReadResult.Available)?.configuration ?: return false
        val oldSsid = AirPlayPersistence.loadManualHotspotSsid(context)
        val oldPass = AirPlayPersistence.loadManualHotspotPassphrase(context)
        val oldSec = AirPlayPersistence.loadManualHotspotSecurity(context)
        val changed = oldSsid != cfg.ssid || oldPass != cfg.passphrase || oldSec != cfg.security
        if (!changed && oldSsid.isNotBlank()) return false
        AirPlayPersistence.saveManualHotspotProfile(
            context = context,
            ssid = cfg.ssid,
            passphrase = cfg.passphrase,
            security = cfg.security,
            band = cfg.band ?: ManualHotspotBand.AUTO,
            channel = cfg.channel ?: 0,
        )
        AutoConnectDiagnostics.record(context, reason)
        return true
    }

    /**
     * For family/multi-driver cars: if multiple trusted iPhones are configured and a different
     * trusted iPhone is currently connected over Bluetooth while the primary one is not,
     * automatically switches the active target to the connected trusted iPhone.
     */
    fun trySwitchToConnectedTrustedIphone(context: Context): String? {
        val trusted = DiPlayPreferences.trustedPhones(context)
        if (trusted.size <= 1) return null
        val adapter = runCatching {
            context.systemService(BluetoothManager::class.java, "bluetooth")?.adapter
        }.getOrNull() ?: return null
        if (!runCatching { adapter.isEnabled }.getOrDefault(false)) return null
        val bondedByAddr = runCatching { adapter.bondedDevices.orEmpty() }
            .getOrDefault(emptySet())
            .associateBy { it.address.uppercase() }
        val currentPrimary = DiPlayPreferences.phoneAddress(context)
        val primaryDevice = currentPrimary?.let { bondedByAddr[it.uppercase()] }
        if (primaryDevice != null && isDeviceConnected(primaryDevice)) return null

        for (candidate in trusted) {
            val dev = bondedByAddr[candidate.address.uppercase()] ?: continue
            if (isDeviceConnected(dev)) {
                if (!candidate.address.equals(currentPrimary, ignoreCase = true)) {
                    val cleanName = deviceDisplayName(dev) ?: candidate.name
                    DiPlayPreferences.savePhone(context, candidate.address, cleanName)
                    AutoConnectDiagnostics.record(context, "switched-connected-trusted-iphone")
                    return cleanName
                }
                return null
            }
        }
        return null
    }

    /** Best-effort check whether the selected (or any trusted) iPhone holds an active BT ACL link. */
    fun isSelectedPhoneConnected(context: Context): Boolean? {
        val trusted = DiPlayPreferences.trustedPhones(context)
        val selected = DiPlayPreferences.phoneAddress(context)
        if (trusted.isEmpty() && selected == null) return null
        val adapter = runCatching {
            context.systemService(BluetoothManager::class.java, "bluetooth")?.adapter
        }.getOrNull() ?: return null
        if (!runCatching { adapter.isEnabled }.getOrDefault(false)) return false
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        val addresses = if (trusted.isNotEmpty()) {
            trusted.map { it.address }
        } else {
            listOfNotNull(selected)
        }
        var sawUnknown = false
        for (addr in addresses) {
            val device = bonded.firstOrNull { it.address.equals(addr, ignoreCase = true) } ?: continue
            when (isDeviceConnectedOrNull(device)) {
                true -> return true
                null -> sawUnknown = true
                false -> Unit
            }
        }
        return if (sawUnknown) null else false
    }

    internal fun isDeviceConnected(device: BluetoothDevice): Boolean =
        isDeviceConnectedOrNull(device) == true

    private fun isDeviceConnectedOrNull(device: BluetoothDevice): Boolean? = try {
        val method = BluetoothDevice::class.java.getMethod("isConnected")
        method.invoke(device) as? Boolean
    } catch (_: Throwable) {
        null
    }
}
