package com.shilapi.xcertplay

import android.app.AlarmManager
import android.content.Context
import android.os.SystemClock
import com.shilapi.xcertplay.compat.systemService
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.SimpleTimeZone
import java.util.TimeZone
import kotlin.math.abs

/**
 * Monotonic, root-free calibrated wall clock for offline Android 4.3/4.4 head units.
 *
 * Offline head units without NTP or cellular time frequently reset to 1970/2014 or drift by hours,
 * breaking scheduled CarPlay night mode and report timestamps. Whenever the iPhone sends iAP2
 * DeviceTimeUpdate (0x4e0b) or opens the local LAN companion page, we anchor the phone's UTC clock
 * and timezone offset against [SystemClock.elapsedRealtime] for the current kernel boot.
 */
internal object PhoneSyncedClock {
    private const val PREFS = "carplaylegacy44_synced_clock"
    private const val KEY_UTC_MS = "anchor_utc_ms"
    private const val KEY_ELAPSED_MS = "anchor_elapsed_ms"
    private const val KEY_TZ_OFFSET_MIN = "tz_offset_min"
    private const val KEY_HAS_TZ = "has_tz_offset"
    private const val KEY_BOOT_ID = "boot_id"
    private const val KEY_SOURCE = "source"

    /** Dates earlier than 2024-01-01T00:00:00Z strongly indicate an uncalibrated/reset RTC. */
    const val MIN_PLAUSIBLE_EPOCH_MS = 1_704_067_200_000L
    const val MAX_PLAUSIBLE_EPOCH_MS = 4_102_444_800_000L // 2100-01-01
    private const val DRIFT_SUSPECT_THRESHOLD_MS = 5 * 60_000L

    data class Snapshot(
        val nowUtcMillis: Long,
        val tzOffsetMinutes: Int?,
        val calibrated: Boolean,
        val source: String?,
        val systemClockSuspect: Boolean,
        val driftSeconds: Long?,
    ) {
        fun localHourMinute(): Pair<Int, Int> {
            val tz = tzOffsetMinutes?.let { SimpleTimeZone(it * 60_000, "Synced") } ?: TimeZone.getDefault()
            val cal = Calendar.getInstance(tz, Locale.US)
            cal.timeInMillis = nowUtcMillis
            return cal.get(Calendar.HOUR_OF_DAY) to cal.get(Calendar.MINUTE)
        }

        fun formatLocal(pattern: String): String {
            val tz = tzOffsetMinutes?.let { SimpleTimeZone(it * 60_000, "Synced") } ?: TimeZone.getDefault()
            return SimpleDateFormat(pattern, Locale.US).apply { timeZone = tz }.format(Date(nowUtcMillis))
        }
    }

    private data class Anchor(
        val utcMs: Long,
        val elapsedMs: Long,
        val tzOffsetMinutes: Int?,
        val bootId: String?,
        val source: String,
    )

    @Volatile private var cachedAnchor: Anchor? = null

    fun updateFromExternal(
        context: Context,
        utcEpochMillis: Long,
        tzOffsetMinutes: Int?,
        source: String,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        currentBootId: String? = BootIdentity.readBootId(context),
    ): Boolean {
        if (utcEpochMillis !in MIN_PLAUSIBLE_EPOCH_MS..MAX_PLAUSIBLE_EPOCH_MS) return false
        val validTz = tzOffsetMinutes?.takeIf { it in -720..840 }
        val anchor = Anchor(
            utcMs = utcEpochMillis,
            elapsedMs = nowElapsedMs,
            tzOffsetMinutes = validTz,
            bootId = currentBootId,
            source = source,
        )
        cachedAnchor = anchor
        runCatching {
            val editor = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_UTC_MS, anchor.utcMs)
                .putLong(KEY_ELAPSED_MS, anchor.elapsedMs)
                .putBoolean(KEY_HAS_TZ, validTz != null)
                .putString(KEY_SOURCE, source)
            if (validTz != null) editor.putInt(KEY_TZ_OFFSET_MIN, validTz) else editor.remove(KEY_TZ_OFFSET_MIN)
            if (currentBootId != null) editor.putString(KEY_BOOT_ID, currentBootId) else editor.remove(KEY_BOOT_ID)
            editor.apply()
        }
        return true
    }

    fun snapshot(
        context: Context,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        currentBootId: String? = BootIdentity.readBootId(context),
    ): Snapshot {
        val anchor = loadAnchor(context)
        val validAnchor = anchor?.takeIf { a ->
            val bootMatches = a.bootId == null || currentBootId == null || a.bootId == currentBootId
            bootMatches && nowElapsedMs >= a.elapsedMs && a.utcMs in MIN_PLAUSIBLE_EPOCH_MS..MAX_PLAUSIBLE_EPOCH_MS
        }
        if (validAnchor != null) {
            val calibratedUtc = validAnchor.utcMs + (nowElapsedMs - validAnchor.elapsedMs)
            val driftMs = calibratedUtc - nowWallMs
            val suspect = nowWallMs < MIN_PLAUSIBLE_EPOCH_MS || abs(driftMs) >= DRIFT_SUSPECT_THRESHOLD_MS
            return Snapshot(
                nowUtcMillis = calibratedUtc,
                tzOffsetMinutes = validAnchor.tzOffsetMinutes,
                calibrated = true,
                source = validAnchor.source,
                systemClockSuspect = suspect,
                driftSeconds = driftMs / 1_000L,
            )
        }
        return Snapshot(
            nowUtcMillis = nowWallMs,
            tzOffsetMinutes = null,
            calibrated = false,
            source = null,
            systemClockSuspect = nowWallMs < MIN_PLAUSIBLE_EPOCH_MS,
            driftSeconds = null,
        )
    }

    fun nowUtcMillis(context: Context): Long = snapshot(context).nowUtcMillis

    fun localHourMinute(context: Context): Pair<Int, Int> = snapshot(context).localHourMinute()

    fun formatLocal(context: Context, pattern: String): String = snapshot(context).formatLocal(pattern)

    fun isSystemClockSuspect(
        context: Context,
        nowWallMs: Long = System.currentTimeMillis(),
    ): Boolean = snapshot(context, nowWallMs = nowWallMs).systemClockSuspect

    fun diagnosticSummary(context: Context): String {
        val nowWall = System.currentTimeMillis()
        val snap = snapshot(context, nowWallMs = nowWall)
        val wallText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(nowWall))
        val calText = snap.formatLocal("yyyy-MM-dd HH:mm:ss")
        return "Clock: system=$wallText calibrated=$calText synced=${snap.calibrated} " +
            "source=${snap.source ?: "none"} tzMin=${snap.tzOffsetMinutes?.toString() ?: "system"} " +
            "driftSec=${snap.driftSeconds?.toString() ?: "unknown"} suspect=${snap.systemClockSuspect}"
    }

    /**
     * Best-effort opt-in sync to Android's system RTC. Tries [AlarmManager.setTime] first (works
     * if the APK has system signature / SET_TIME permission), then optionally tries `su` on rooted
     * head units. Never runs automatically without an explicit user tap.
     */
    fun trySyncSystemClock(context: Context, allowRootFallback: Boolean = true): SyncOutcome {
        val snap = snapshot(context)
        if (!snap.calibrated) {
            return SyncOutcome(false, "尚未从 iPhone 或手机网页获取到准确时间，请先连接一次 CarPlay 或扫码打开手机助手。")
        }
        val utcMs = snap.nowUtcMillis
        val alarmResult = runCatching {
            val alarm = context.systemService(AlarmManager::class.java, "alarm")
                ?: error("AlarmManager unavailable")
            alarm.setTime(utcMs)
            true
        }
        if (alarmResult.getOrDefault(false)) {
            return SyncOutcome(true, "已通过系统权限同步车机时间为 ${snap.formatLocal("yyyy-MM-dd HH:mm:ss")}")
        }
        if (!allowRootFallback) {
            return SyncOutcome(
                false,
                "普通应用无权修改系统时钟（App 内部已自动使用校准时间 ${snap.formatLocal("HH:mm")}，日夜模式与日志均已准确）。",
            )
        }
        // Android 4.3/4.4 toolbox `date -s YYYYMMDD.HHmmss` expects local time; try su safely.
        val formattedLocal = snap.formatLocal("yyyyMMdd.HHmmss")
        val rootOk = runCatching {
            val proc = ProcessBuilder("su", "-c", "date -s $formattedLocal")
                .redirectErrorStream(true)
                .start()
            val finished = waitForProcess(proc, 4_000L)
            finished && proc.exitValue() == 0
        }.getOrDefault(false)
        return if (rootOk) {
            SyncOutcome(true, "已通过 Root 同步车机系统时间为 ${snap.formatLocal("yyyy-MM-dd HH:mm:ss")}")
        } else {
            SyncOutcome(
                false,
                "未能修改车机系统时间（未获取系统签名或 Root 权限）。但无需担心：App 内部已自动使用手机校准时间（当前 ${snap.formatLocal("HH:mm")}），定时日夜模式与日志时间已生效。",
            )
        }
    }

    data class SyncOutcome(val success: Boolean, val message: String)

    private fun waitForProcess(proc: Process, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            try {
                proc.exitValue()
                return true
            } catch (_: IllegalThreadStateException) {
                runCatching { Thread.sleep(100L) }
            }
        }
        runCatching { proc.destroy() }
        return false
    }

    private fun loadAnchor(context: Context): Anchor? {
        cachedAnchor?.let { return it }
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val utc = prefs.getLong(KEY_UTC_MS, 0L)
            if (utc <= 0L) return null
            val elapsed = prefs.getLong(KEY_ELAPSED_MS, -1L)
            if (elapsed < 0L) return null
            val tz = if (prefs.getBoolean(KEY_HAS_TZ, false)) prefs.getInt(KEY_TZ_OFFSET_MIN, 0) else null
            val bootId = prefs.getString(KEY_BOOT_ID, null)
            val source = prefs.getString(KEY_SOURCE, null) ?: "saved"
            Anchor(utc, elapsed, tz, bootId, source).also { cachedAnchor = it }
        }.getOrNull()
    }

    internal fun resetForTest(context: Context? = null) {
        cachedAnchor = null
        context?.applicationContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.clear()?.commit()
    }
}
