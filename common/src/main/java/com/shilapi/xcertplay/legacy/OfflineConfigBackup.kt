package com.shilapi.xcertplay.legacy

import android.content.Context
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.NightModePolicy
import com.shilapi.xcertplay.compat.CharsetsCompat
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import org.json.JSONObject
import java.io.File

/**
 * Offline JSON settings backup/restore (for U-disk migration & post-factory-reset recovery) and
 * local storage/log cache management for space-constrained Android 4.3/4.4 head units.
 */
internal object OfflineConfigBackup {
    const val SCHEMA_VERSION = 1
    const val BACKUP_FOLDER_NAME = "CarPlayLegacy44-backups"
    private const val LOW_STORAGE_THRESHOLD_BYTES = 32L * 1024L * 1024L

    data class StorageHealth(
        val logBytes: Long,
        val logFileCount: Int,
        val apkCacheBytes: Long,
        val apkCacheCount: Int,
        val internalFreeBytes: Long,
        val lowStorage: Boolean,
    )

    data class RestoreSummary(
        val appliedFields: Int,
        val restoredHotspotCredentials: Boolean,
        val restoredSteeringKeys: Int,
    )

    fun exportJson(context: Context, includeHotspotSecret: Boolean): String {
        val root = JSONObject()
        root.put("schemaVersion", SCHEMA_VERSION)
        root.put("app", "CarPlayLegacy44")
        root.put("wirelessEnabled", AirPlayPersistence.loadWirelessEnabled(context))
        root.put("hotspotMode", AirPlayPersistence.loadWirelessHotspotMode(context).name)
        root.put("p2pFallbackManual", AirPlayPersistence.loadHotspotP2pFallbackToManual(context))
        root.put("disableWifiBeforeAp", AirPlayPersistence.loadDisableWifiBeforeAp(context))
        root.put("displayScaleTenths", AirPlayPersistence.loadDisplayScaleTenths(context))
        root.put("widthPhysicalMm", AirPlayPersistence.loadWidthPhysicalMm(context))
        root.put("fps", AirPlayPersistence.loadFps(context))
        root.put("hevcEnabled", AirPlayPersistence.loadHevcEnabled(context))
        root.put("nightModePolicy", AirPlayPersistence.loadNightModePolicy(context).storageKey)
        root.put("nightModeStartMinute", AirPlayPersistence.loadNightModeStartMinute(context))
        root.put("nightModeEndMinute", AirPlayPersistence.loadNightModeEndMinute(context))
        root.put("rightHandDrive", AirPlayPersistence.loadRightHandDrive(context))
        root.put("oemLabel", AirPlayPersistence.loadOemLabel(context))
        root.put("quickAssistEnabled", AirPlayPersistence.loadQuickAssistEnabled(context))
        root.put("quickAssistDockRight", AirPlayPersistence.loadQuickAssistDockRight(context))
        root.put("showConnectionLogByDefault", AirPlayPersistence.loadShowConnectionLogByDefault(context))
        root.put("carBluetoothAudio", AirPlayPersistence.loadCarBluetoothAudio(context))
        root.put("mediaBufferMillis", AirPlayPersistence.loadMediaBufferMillis(context))
        root.put("geelyAudioRouting", AirPlayPersistence.loadGeelyAudioRouting(context))
        root.put("autoConnect", DiPlayPreferences.autoConnect(context))
        root.put("autoStartHotspot", DiPlayPreferences.autoStartHotspot(context))
        root.put("autoStartOnBoot", AirPlayPersistence.loadAutoStartOnBoot(context))
        root.put("silentBackgroundConnect", AirPlayPersistence.loadSilentBackgroundConnect(context))
        root.put("bootStartDelaySeconds", AirPlayPersistence.loadBootStartDelaySeconds(context))

        if (includeHotspotSecret) {
            val hotspot = JSONObject()
            hotspot.put("ssid", AirPlayPersistence.loadManualHotspotSsid(context))
            hotspot.put("passphrase", AirPlayPersistence.loadManualHotspotPassphrase(context))
            hotspot.put("security", AirPlayPersistence.loadManualHotspotSecurity(context).name)
            hotspot.put("band", AirPlayPersistence.loadManualHotspotBand(context).name)
            hotspot.put("channel", AirPlayPersistence.loadManualHotspotChannel(context))
            root.put("manualHotspot", hotspot)
        }

        val keysObj = JSONObject()
        for ((action, code) in SteeringKeyMap.allBindings(context)) {
            keysObj.put(action.storageKey, code)
        }
        root.put("steeringKeys", keysObj)
        return root.toString(2)
    }

    fun importJson(context: Context, rawJson: String): RestoreSummary {
        val root = JSONObject(rawJson)
        val version = root.optInt("schemaVersion", -1)
        require(version == SCHEMA_VERSION) { "不支持的备份文件格式（schemaVersion=$version）" }

        var count = 0
        if (root.has("wirelessEnabled")) {
            AirPlayPersistence.saveWirelessEnabled(context, root.getBoolean("wirelessEnabled")); count++
        }
        root.optString("hotspotMode").takeIf { it.isNotBlank() }?.let { name ->
            WirelessHotspotMode.entries.firstOrNull { it.name == name }?.let {
                AirPlayPersistence.saveWirelessHotspotMode(context, it); count++
            }
        }
        if (root.has("p2pFallbackManual")) {
            AirPlayPersistence.saveHotspotP2pFallbackToManual(context, root.getBoolean("p2pFallbackManual")); count++
        }
        if (root.has("disableWifiBeforeAp")) {
            AirPlayPersistence.saveDisableWifiBeforeAp(context, root.getBoolean("disableWifiBeforeAp")); count++
        }
        if (root.has("displayScaleTenths")) {
            AirPlayPersistence.saveDisplayScaleTenths(context, root.getInt("displayScaleTenths")); count++
        }
        if (root.has("widthPhysicalMm")) {
            AirPlayPersistence.saveWidthPhysicalMm(context, root.getInt("widthPhysicalMm")); count++
        }
        if (root.has("fps")) {
            AirPlayPersistence.saveFps(context, root.getInt("fps")); count++
        }
        if (root.has("hevcEnabled")) {
            AirPlayPersistence.saveHevcEnabled(context, root.getBoolean("hevcEnabled")); count++
        }
        root.optString("nightModePolicy").takeIf { it.isNotBlank() }?.let {
            AirPlayPersistence.saveNightModePolicy(context, NightModePolicy.fromStorageKey(it)); count++
        }
        if (root.has("nightModeStartMinute")) {
            AirPlayPersistence.saveNightModeStartMinute(context, root.getInt("nightModeStartMinute")); count++
        }
        if (root.has("nightModeEndMinute")) {
            AirPlayPersistence.saveNightModeEndMinute(context, root.getInt("nightModeEndMinute")); count++
        }
        if (root.has("rightHandDrive")) {
            AirPlayPersistence.saveRightHandDrive(context, root.getBoolean("rightHandDrive")); count++
        }
        root.optString("oemLabel").takeIf { it.isNotBlank() }?.let {
            AirPlayPersistence.saveOemLabel(context, it.take(24)); count++
        }
        if (root.has("quickAssistEnabled")) {
            AirPlayPersistence.saveQuickAssistEnabled(context, root.getBoolean("quickAssistEnabled")); count++
        }
        if (root.has("quickAssistDockRight")) {
            AirPlayPersistence.saveQuickAssistDockRight(context, root.getBoolean("quickAssistDockRight")); count++
        }
        if (root.has("showConnectionLogByDefault")) {
            AirPlayPersistence.saveShowConnectionLogByDefault(context, root.getBoolean("showConnectionLogByDefault")); count++
        }
        if (root.has("carBluetoothAudio")) {
            AirPlayPersistence.saveCarBluetoothAudio(context, root.getBoolean("carBluetoothAudio")); count++
        }
        if (root.has("mediaBufferMillis")) {
            AirPlayPersistence.saveMediaBufferMillis(context, root.getInt("mediaBufferMillis")); count++
        }
        if (root.has("geelyAudioRouting")) {
            AirPlayPersistence.saveGeelyAudioRouting(context, root.getBoolean("geelyAudioRouting")); count++
        }
        if (root.has("autoConnect")) {
            DiPlayPreferences.saveAutoConnect(context, root.getBoolean("autoConnect")); count++
        }
        if (root.has("autoStartHotspot")) {
            DiPlayPreferences.saveAutoStartHotspot(context, root.getBoolean("autoStartHotspot")); count++
        }
        if (root.has("autoStartOnBoot")) {
            AirPlayPersistence.saveAutoStartOnBoot(context, root.getBoolean("autoStartOnBoot")); count++
        }
        if (root.has("silentBackgroundConnect")) {
            AirPlayPersistence.saveSilentBackgroundConnect(context, root.getBoolean("silentBackgroundConnect")); count++
        }
        if (root.has("bootStartDelaySeconds")) {
            AirPlayPersistence.saveBootStartDelaySeconds(context, root.getInt("bootStartDelaySeconds")); count++
        }

        var restoredHotspot = false
        root.optJSONObject("manualHotspot")?.let { hs ->
            val ssid = hs.optString("ssid", "")
            val pass = hs.optString("passphrase", "")
            val sec = ManualHotspotSecurity.entries.firstOrNull { it.name == hs.optString("security") }
                ?: if (pass.isEmpty()) ManualHotspotSecurity.OPEN else ManualHotspotSecurity.WPA2
            val band = ManualHotspotBand.entries.firstOrNull { it.name == hs.optString("band") }
                ?: ManualHotspotBand.AUTO
            val channel = hs.optInt("channel", 0)
            if (ssid.isNotBlank()) {
                AirPlayPersistence.saveManualHotspotProfile(context, ssid, pass, sec, band, channel)
                restoredHotspot = true
                count++
            }
        }

        var restoredKeys = 0
        root.optJSONObject("steeringKeys")?.let { keys ->
            for (action in SteeringKeyMap.Action.values()) {
                if (keys.has(action.storageKey)) {
                    val code = keys.optInt(action.storageKey, 0)
                    if (code > 0) {
                        SteeringKeyMap.setKeyCode(context, action, code)
                        restoredKeys++
                    }
                }
            }
        }
        return RestoreSummary(count, restoredHotspot, restoredKeys)
    }

    fun inspectStorageHealth(context: Context): StorageHealth {
        val logDir = File(context.filesDir, "logs")
        val logFiles = logDir.listFiles()?.filter { it.isFile }.orEmpty()
        val logBytes = logFiles.sumOf { it.length() }

        val apkDir = LegacyApkInstaller.stagingDir(context)
        val apkFiles = apkDir.listFiles()?.filter { it.isFile }.orEmpty()
        val apkBytes = apkFiles.sumOf { it.length() }

        val free = runCatching { context.filesDir.usableSpace }.getOrDefault(0L)
        return StorageHealth(
            logBytes = logBytes,
            logFileCount = logFiles.size,
            apkCacheBytes = apkBytes,
            apkCacheCount = apkFiles.size,
            internalFreeBytes = free,
            lowStorage = free in 1L until LOW_STORAGE_THRESHOLD_BYTES,
        )
    }

    fun clearLogsAndApkCache(context: Context): Long {
        var reclaimed = 0L
        File(context.filesDir, "logs").listFiles()?.forEach { file ->
            if (file.isFile) {
                val len = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) reclaimed += len
            }
        }
        LegacyApkInstaller.stagingDir(context).listFiles()?.forEach { file ->
            if (file.isFile) {
                val len = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) reclaimed += len
            }
        }
        return reclaimed
    }

    fun readUtf8Bounded(file: File, maxBytes: Int = 256 * 1024): String {
        val len = file.length()
        require(len in 1..maxBytes) { "配置文件大小异常（${len} B）" }
        return String(file.readBytes(), CharsetsCompat.UTF_8)
    }
}
