package com.shilapi.xcertplay.legacy

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.AudioBehaviorDiagnostics
import com.shilapi.xcertplay.AutoConnectDiagnostics
import com.shilapi.xcertplay.AutoConnectSelfCheck
import com.shilapi.xcertplay.DiagnosticExportStore
import com.shilapi.xcertplay.DiagnosticRedactor
import com.shilapi.xcertplay.DiagnosticStorageTargets
import com.shilapi.xcertplay.DiPlayBootstrap
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.SessionLogFile
import com.shilapi.xcertplay.StartupDiagnosticSnapshot
import com.shilapi.xcertplay.network.CarHotspotStatus
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports redacted diagnostic reports, preferring writable external USB/SD volumes before falling
 * back to KitKat app-owned external dirs, primary shared storage, and private storage.
 */
internal object LegacyDiagnosticExport {
    internal const val EXPORT_FOLDER_NAME = "CarPlayLegacy44-diagnostics"

    data class Attempt(val path: String, val error: String)

    enum class LocationKind {
        EXTERNAL_USB,
        PRIMARY_SHARED,
        APP_PRIVATE,
    }

    data class Result(
        val path: String,
        val usedPrivateStorage: Boolean,
        val locationKind: LocationKind = if (usedPrivateStorage) LocationKind.APP_PRIVATE else LocationKind.EXTERNAL_USB,
        val sizeBytes: Long = 0L,
        val failedAttempts: List<Attempt> = emptyList(),
    )

    fun export(
        context: Context,
        fileName: String,
        preferredTarget: DiagnosticStorageTargets.Target? = null,
    ): Result {
        val report = buildReport(context)
        val failures = mutableListOf<Attempt>()

        if (preferredTarget != null) {
            return exportToExplicitTarget(context, preferredTarget, fileName, report, failures)
        }

        val discovered = DiagnosticStorageTargets.discover(context).filter { !it.readOnly }
        for (target in discovered.filter { !it.primary }) {
            trySaveVolume(context, target, fileName, report, LocationKind.EXTERNAL_USB, failures)
                ?.let { return it }
        }
        for (extDir in secondaryExternalAppDirs(context)) {
            trySaveFolder(context, File(extDir, EXPORT_FOLDER_NAME), fileName, report, LocationKind.EXTERNAL_USB, failures)
                ?.let { return it }
        }
        for (target in discovered.filter { it.primary }) {
            trySaveVolume(context, target, fileName, report, LocationKind.PRIMARY_SHARED, failures)
                ?.let { return it }
        }

        val file = DiagnosticExportStore.writeNewVerifiedFile(File(context.filesDir, "diagnostics"), fileName, report)
        return Result(
            path = file.path,
            usedPrivateStorage = true,
            locationKind = LocationKind.APP_PRIVATE,
            sizeBytes = file.length(),
            failedAttempts = failures,
        )
    }

    private fun exportToExplicitTarget(
        context: Context,
        target: DiagnosticStorageTargets.Target,
        fileName: String,
        report: String,
        failures: MutableList<Attempt>,
    ): Result {
        val kind = if (target.primary) LocationKind.PRIMARY_SHARED else LocationKind.EXTERNAL_USB
        trySaveVolume(context, target, fileName, report, kind, failures)?.let { return it }

        val rootPrefix = target.directory.path.trimEnd('/') + "/"
        val matchingAppDir = secondaryExternalAppDirs(context).firstOrNull { dir ->
            runCatching { dir.canonicalPath.startsWith(rootPrefix) }.getOrDefault(false)
        }
        if (matchingAppDir != null) {
            trySaveFolder(context, File(matchingAppDir, EXPORT_FOLDER_NAME), fileName, report, kind, failures)
                ?.let { return it }
        }

        val reason = failures.joinToString("; ") { "${it.path}: ${it.error}" }
        throw IOException("无法写入所选磁盘（$reason）")
    }

    private fun trySaveVolume(
        context: Context,
        target: DiagnosticStorageTargets.Target,
        fileName: String,
        report: String,
        kind: LocationKind,
        failures: MutableList<Attempt>,
    ): Result? = runCatching {
        val uri = DiagnosticExportStore.saveSelected(context, target, fileName, report, EXPORT_FOLDER_NAME)
        val file = File(uri.path ?: File(File(target.directory, EXPORT_FOLDER_NAME), fileName).path)
        completeExternalExport(context, file, kind, failures)
    }.onFailure { error ->
        failures += Attempt(target.directory.path, summarizeError(error))
    }.getOrNull()

    private fun trySaveFolder(
        context: Context,
        folder: File,
        fileName: String,
        report: String,
        kind: LocationKind,
        failures: MutableList<Attempt>,
    ): Result? = runCatching {
        val file = DiagnosticExportStore.writeNewVerifiedFile(folder, fileName, report)
        completeExternalExport(context, file, kind, failures)
    }.onFailure { error ->
        failures += Attempt(folder.path, summarizeError(error))
    }.getOrNull()

    private fun completeExternalExport(
        context: Context,
        file: File,
        kind: LocationKind,
        failures: List<Attempt>,
    ): Result {
        runCatching {
            MediaScannerConnection.scanFile(
                context.applicationContext ?: context,
                arrayOf(file.path),
                arrayOf("text/plain"),
                null,
            )
        }
        return Result(
            path = file.path,
            usedPrivateStorage = false,
            locationKind = kind,
            sizeBytes = file.length(),
            failedAttempts = failures,
        )
    }

    private fun secondaryExternalAppDirs(context: Context): List<File> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) return emptyList()
        return runCatching { context.getExternalFilesDirs(null) }.getOrNull()
            ?.drop(1)?.filterNotNull() ?: emptyList()
    }

    private fun summarizeError(error: Throwable): String {
        val message = error.message?.trim().orEmpty()
        return if (message.isNotEmpty()) "${error.javaClass.simpleName}: $message" else error.javaClass.simpleName
    }

    @Suppress("DEPRECATION")
    fun buildReport(context: Context): String {
        val stamp = com.shilapi.xcertplay.PhoneSyncedClock.formatLocal(context, "yyyy-MM-dd HH:mm:ss")
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "unknown"
        val code = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionCode
        }.getOrNull() ?: 0
        val mode = AirPlayPersistence.loadWirelessHotspotMode(context)
        val apState = if (mode == WirelessHotspotMode.MANUAL) {
            CarHotspotStatus.isEnabled(context)
        } else {
            null
        }
        val authentication = runCatching { DiPlayBootstrap.ensure(context) }.isSuccess

        val flushed = com.shilapi.xcertplay.AsyncDiagnosticLog.awaitIdle(2_000L)
        return buildString {
            appendLine("--- CarPlayLegacy44 diagnostics ---")
            appendLine("Generated: $stamp")
            appendLine(com.shilapi.xcertplay.PhoneSyncedClock.diagnosticSummary(context))
            appendLine("Application: ${context.packageName} version=$version code=$code")
            appendLine("Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
            appendLine("Head unit: ${Build.MANUFACTURER} ${Build.MODEL}; board=${Build.BOARD}")
            appendLine("Build: ${Build.DISPLAY}; hardware=${Build.HARDWARE}")
            appendLine(
                "Transport: ${if (AirPlayPersistence.loadWirelessEnabled(context)) "wireless" else "USB"}; " +
                    "hotspotMode=$mode apEnabled=${apState ?: "unreadable"}",
            )
            appendLine(
                "Saved auto settings: connectWhenOpened=${DiPlayPreferences.autoConnect(context)} " +
                    "openAfterBoot=${AirPlayPersistence.loadAutoStartOnBoot(context)} " +
                    "silentBackground=${AirPlayPersistence.loadSilentBackgroundConnect(context)} " +
                    "autoStartHotspot=${DiPlayPreferences.autoStartHotspot(context)}",
            )
            appendLine(
                "Selected phone present: ${DiPlayPreferences.phoneAddress(context) != null}; " +
                    "hotspot profile saved: ${AirPlayPersistence.loadManualHotspotSsid(context).isNotBlank()}",
            )
            appendLine(
                "Display: scale=${AirPlayPersistence.loadDisplayScaleTenths(context) * 10}% " +
                    "fps=${AirPlayPersistence.loadFps(context)} " +
                    "hevc=${AirPlayPersistence.loadHevcEnabled(context)}",
            )
            appendLine(
                "Audio: bufferMs=${AirPlayPersistence.loadMediaBufferMillis(context)} " +
                    "carBluetoothAudio=${AirPlayPersistence.loadCarBluetoothAudio(context)} " +
                    "geelyRouting=${AirPlayPersistence.loadGeelyAudioRouting(context)}",
            )
            appendLine("Crypto: chacha=${com.shilapi.xcertplay.airplay.AirPlayCrypto.chachaImplementation}")
            appendLine(
                "PERF caps api=${Build.VERSION.SDK_INT} abi=${primaryAbi()} " +
                    "cores=${Runtime.getRuntime().availableProcessors().coerceAtLeast(1)} " +
                    "heapMaxMb=${Runtime.getRuntime().maxMemory() / (1024L * 1024L)} " +
                    "chacha=${com.shilapi.xcertplay.airplay.AirPlayCrypto.chachaImplementation}",
            )
            appendLine("MFi target: ${mfiTargetName(AirPlayPersistence.loadMfiTarget(context))}; authentication ready: $authentication")
            appendLine()
            appendLine(AutoConnectSelfCheck.report(context))
            appendLine(AutoConnectDiagnostics.report(context))
            appendLine(StartupDiagnosticSnapshot.report(context))
            appendLine(AudioBehaviorDiagnostics.exportSummary(flushed))
            appendLine()
            for (name in SessionLogFile.REPORT_NAMES) {
                val file = File(context.filesDir, "logs/$name")
                if (!file.isFile) continue
                appendLine("--- $name ---")
                file.useLines { lines -> lines.forEach { line -> DiagnosticRedactor.redact(line)?.let { appendLine(it) } } }
            }
        }
    }

    private fun mfiTargetName(target: MfiTarget): String = when (target) {
        MfiTarget.LOCAL -> "LOCAL"
        MfiTarget.USB_CH341 -> "USB_CH341"
        MfiTarget.I2C -> "I2C"
        MfiTarget.REMOTE -> "REMOTE"
    }

    @Suppress("DEPRECATION")
    private fun primaryAbi(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Build.SUPPORTED_ABIS?.firstOrNull().orEmpty().ifEmpty { Build.CPU_ABI ?: "unknown" }
        } else {
            Build.CPU_ABI ?: "unknown"
        }
}
