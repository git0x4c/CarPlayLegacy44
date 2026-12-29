package com.shilapi.xcertplay

import android.content.Context
import android.os.Build
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClient
import com.shilapi.xcertplay.orchestration.MfiTarget
import java.io.File
import java.security.MessageDigest

/** Installs the private beta's experimental identity. It has no remote fallback. */
internal object DiPlayBootstrap {
    @Volatile private var ready = false

    fun isReady(): Boolean = ready

    @Synchronized fun ensure(context: Context) {
        if (ready) return
        val privateData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            context.noBackupFilesDir
        } else {
            // Android 4.3 has no separate no-backup directory; the app-private files dir is
            // protected by the manifest's allowBackup=false setting.
            context.filesDir
        }
        val target = File(privateData, LocalMfiAuthenticationClient.DIRECTORY)
        if (!target.exists()) {
            val staging = File(privateData, "offline-mfi-staging")
            staging.deleteRecursively()
            check(staging.mkdirs()) { "Could not prepare local authentication" }
            staging.setReadable(false, false); staging.setReadable(true, true)
            staging.setExecutable(false, false); staging.setExecutable(true, true)
            try {
                for (name in listOf("identity.pk8", "certificate.p7b")) {
                    val file = File(staging, name)
                    context.assets.open("offline-mfi/$name").use { input ->
                        file.outputStream().use { output -> input.copyTo(output) }
                    }
                    file.setReadable(false, false); file.setReadable(true, true)
                    file.setWritable(false, false); file.setWritable(true, true)
                }
                LocalMfiAuthenticationClient.load(staging)
                check(staging.renameTo(target)) { "Could not install local authentication" }
            } finally {
                staging.deleteRecursively()
            }
        }
        LocalMfiAuthenticationClient.loadCached(target)
        AirPlayPersistence.saveMfiTarget(context, MfiTarget.LOCAL)
        AirPlayPersistence.saveDebugLogsEnabled(context, false)
        ready = true
    }

    fun deviceId(identity: AirPlayIdentity): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(identity.publicKey).take(6).toByteArray()
        bytes[0] = ((bytes[0].toInt() and 0xfc) or 0x02).toByte()
        return bytes.joinToString(":") { "%02X".format(it.toInt() and 0xff) }
    }
}

internal object DiPlayPreferences {
    data class TrustedPhone(val address: String, val name: String)

    private const val KEY_PAUSE_WALL = "manual_disconnect_paused_until"
    private const val KEY_PAUSE_ELAPSED = "manual_disconnect_pause_until_elapsed"
    private const val KEY_PAUSE_BOOT_ID = "manual_disconnect_pause_boot_id"
    private const val KEY_TRUSTED_PHONES = "trusted_phones_json"
    private const val MAX_VALID_PAUSE_MILLIS = 30 * 60_000L

    private fun prefs(context: Context) = context.getSharedPreferences("diplay", Context.MODE_PRIVATE)
    fun phoneAddress(context: Context): String? = prefs(context).getString("phone_address", null)
    fun phoneName(context: Context): String = prefs(context).getString("phone_name", null) ?: "Your iPhone"
    fun phoneUsesGeelyBluetooth(context: Context): Boolean = prefs(context).getBoolean("phone_uses_geely_h52_bluetooth", false)
    fun phoneSelectedForTransport(context: Context, geelyBluetooth: Boolean): Boolean =
        phoneAddress(context) != null && phoneUsesGeelyBluetooth(context) == geelyBluetooth
    fun savePhone(context: Context, address: String, name: String, geelyBluetooth: Boolean = false) {
        prefs(context).edit()
            .putString("phone_address", address)
            .putString("phone_name", name)
            .putBoolean("phone_uses_geely_h52_bluetooth", geelyBluetooth)
            .apply()
        // Keep the primary selected phone inside the trusted list so single-phone and multi-phone stay in sync.
        ensurePhoneInTrustedList(context, address, name)
    }

    /** Ordered trusted iPhones for family/multi-driver auto-connect (primary first). */
    fun trustedPhones(context: Context): List<TrustedPhone> {
        val raw = prefs(context).getString(KEY_TRUSTED_PHONES, null)
        val parsed = mutableListOf<TrustedPhone>()
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = org.json.JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val addr = obj.optString("address").trim()
                    val name = obj.optString("name").trim().ifEmpty { "iPhone" }
                    if (addr.isNotEmpty() && parsed.none { it.address.equals(addr, ignoreCase = true) }) {
                        parsed += TrustedPhone(addr, name)
                    }
                }
            }
        }
        val primary = phoneAddress(context)
        if (primary != null && parsed.none { it.address.equals(primary, ignoreCase = true) }) {
            parsed.add(0, TrustedPhone(primary, phoneName(context)))
        }
        return parsed
    }

    fun saveTrustedPhones(context: Context, phones: List<TrustedPhone>) {
        val deduped = mutableListOf<TrustedPhone>()
        for (phone in phones) {
            val addr = phone.address.trim()
            if (addr.isEmpty()) continue
            if (deduped.none { it.address.equals(addr, ignoreCase = true) }) {
                deduped += TrustedPhone(addr, phone.name.trim().ifEmpty { "iPhone" })
            }
        }
        val arr = org.json.JSONArray()
        for (p in deduped) {
            arr.put(org.json.JSONObject().put("address", p.address).put("name", p.name))
        }
        val editor = prefs(context).edit().putString(KEY_TRUSTED_PHONES, arr.toString())
        val currentPrimary = phoneAddress(context)
        if (deduped.isNotEmpty() && (currentPrimary == null || deduped.none { it.address.equals(currentPrimary, ignoreCase = true) })) {
            editor.putString("phone_address", deduped.first().address)
                .putString("phone_name", deduped.first().name)
        }
        editor.apply()
    }

    fun isTrustedPhone(context: Context, address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        return trustedPhones(context).any { it.address.equals(address, ignoreCase = true) }
    }

    private fun ensurePhoneInTrustedList(context: Context, address: String, name: String) {
        val existing = trustedPhones(context).toMutableList()
        val idx = existing.indexOfFirst { it.address.equals(address, ignoreCase = true) }
        if (idx >= 0) {
            existing[idx] = TrustedPhone(address, name)
        } else {
            existing.add(0, TrustedPhone(address, name))
        }
        val arr = org.json.JSONArray()
        for (p in existing) {
            arr.put(org.json.JSONObject().put("address", p.address).put("name", p.name))
        }
        prefs(context).edit().putString(KEY_TRUSTED_PHONES, arr.toString()).apply()
    }

    fun autoConnect(context: Context) = prefs(context).getBoolean("auto_connect", false)
    fun saveAutoConnect(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("auto_connect", value).apply()
    }
    /** Opt-in: switch the car's own access point on during an unattended start. */
    fun autoStartHotspot(context: Context) = prefs(context).getBoolean("auto_start_hotspot", false)
    fun saveAutoStartHotspot(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("auto_start_hotspot", value).apply()
    }
    /** Wall-clock deadline (epoch ms) during which manual Disconnect suppresses auto-connect. */
    fun manualDisconnectPausedUntil(context: Context): Long =
        prefs(context).getLong(KEY_PAUSE_WALL, 0L)
    fun saveManualDisconnectPausedUntil(context: Context, epochMillis: Long) {
        prefs(context).edit()
            .putLong(KEY_PAUSE_WALL, epochMillis)
            .remove(KEY_PAUSE_ELAPSED)
            .remove(KEY_PAUSE_BOOT_ID)
            .apply()
    }

    /**
     * Records a manual-disconnect pause anchored to monotonic uptime and kernel boot_id so an
     * offline Android 4.4 RTC reset back to 1970/2014 never freezes auto-connect forever.
     */
    fun pauseManualDisconnect(
        context: Context,
        durationMillis: Long = com.shilapi.xcertplay.legacy.AutoConnectPause.MANUAL_PAUSE_MILLIS,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime(),
        currentBootId: String? = BootIdentity.readBootId(context),
    ) {
        val editor = prefs(context).edit()
            .putLong(KEY_PAUSE_WALL, nowWallMs + durationMillis)
            .putLong(KEY_PAUSE_ELAPSED, nowElapsedMs + durationMillis)
        if (currentBootId != null) editor.putString(KEY_PAUSE_BOOT_ID, currentBootId) else editor.remove(KEY_PAUSE_BOOT_ID)
        editor.apply()
    }

    fun clearManualDisconnectPause(context: Context) {
        prefs(context).edit()
            .putLong(KEY_PAUSE_WALL, 0L)
            .remove(KEY_PAUSE_ELAPSED)
            .remove(KEY_PAUSE_BOOT_ID)
            .apply()
    }

    /**
     * Returns true only when a manual disconnect pause is genuinely active within the current
     * boot. Across a reboot or an offline RTC reset back to 1970/2014, returns false.
     */
    fun isManualDisconnectPaused(
        context: Context,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime(),
        currentBootId: String? = BootIdentity.readBootId(context),
    ): Boolean {
        val p = prefs(context)
        val savedBootId = p.getString(KEY_PAUSE_BOOT_ID, null)
        if (savedBootId != null && currentBootId != null && savedBootId != currentBootId) {
            return false
        }
        val elapsedUntil = p.getLong(KEY_PAUSE_ELAPSED, -1L)
        if (elapsedUntil > 0L) {
            val remaining = elapsedUntil - nowElapsedMs
            return remaining in 1L..MAX_VALID_PAUSE_MILLIS
        }
        val wallUntil = p.getLong(KEY_PAUSE_WALL, 0L)
        if (wallUntil <= 0L) return false
        val remaining = wallUntil - nowWallMs
        return remaining in 1L..MAX_VALID_PAUSE_MILLIS
    }
}
