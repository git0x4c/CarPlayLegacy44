package com.shilapi.xcertplay

import android.content.Context
import java.util.Locale

/**
 * Controls how CarPlay day/night appearance is selected.
 *
 * Most Android 4.4 head units never update `Configuration.UI_MODE_NIGHT_MASK`, and offline head
 * units often suffer from RTC drift or resets. [AUTO_TIME] uses [PhoneSyncedClock] (fed by iAP2
 * DeviceTimeUpdate 0x4e0b and the LAN companion) together with user-configurable start/end times.
 */
enum class NightModePolicy(val storageKey: String, val labelZh: String) {
    AUTO_TIME("auto_time", "按时间自动（18:30–06:30）"),
    FOLLOW_SYSTEM("follow_system", "跟随车机系统"),
    ALWAYS_DARK("always_dark", "始终深色"),
    ALWAYS_LIGHT("always_light", "始终浅色"),
    ;

    fun displayLabelZh(context: Context): String = when (this) {
        AUTO_TIME -> {
            val start = AirPlayPersistence.loadNightModeStartMinute(context)
            val end = AirPlayPersistence.loadNightModeEndMinute(context)
            "按时间自动（${formatMinuteOfDay(start)}–${formatMinuteOfDay(end)}）"
        }
        else -> labelZh
    }

    companion object {
        const val NIGHT_START_MINUTE = 18 * 60 + 30 // 18:30
        const val NIGHT_END_MINUTE = 6 * 60 + 30    // 06:30

        val START_PRESETS = listOf(
            17 * 60 + 30,
            18 * 60,
            18 * 60 + 30,
            19 * 60,
            19 * 60 + 30,
            20 * 60,
        )
        val END_PRESETS = listOf(
            5 * 60 + 30,
            6 * 60,
            6 * 60 + 30,
            7 * 60,
            7 * 60 + 30,
        )

        fun formatMinuteOfDay(minuteOfDay: Int): String {
            val clamped = ((minuteOfDay % (24 * 60)) + 24 * 60) % (24 * 60)
            return String.format(Locale.US, "%02d:%02d", clamped / 60, clamped % 60)
        }

        fun fromStorageKey(key: String?): NightModePolicy =
            values().firstOrNull { it.storageKey == key } ?: AUTO_TIME

        fun isScheduledNight(
            hourOfDay: Int,
            minuteOfHour: Int,
            startMinute: Int = NIGHT_START_MINUTE,
            endMinute: Int = NIGHT_END_MINUTE,
        ): Boolean {
            val minuteOfDay = hourOfDay * 60 + minuteOfHour
            return if (startMinute == endMinute) {
                false
            } else if (startMinute > endMinute) {
                // Overnight window, e.g. 18:30 -> 06:30
                minuteOfDay >= startMinute || minuteOfDay < endMinute
            } else {
                minuteOfDay in startMinute until endMinute
            }
        }

        fun resolve(
            policy: NightModePolicy,
            systemUiMode: Int,
            hourOfDay: Int,
            minuteOfHour: Int,
            startMinute: Int = NIGHT_START_MINUTE,
            endMinute: Int = NIGHT_END_MINUTE,
        ): Boolean? = when (policy) {
            ALWAYS_DARK -> true
            ALWAYS_LIGHT -> false
            FOLLOW_SYSTEM -> nightModeOrNull(systemUiMode)
            AUTO_TIME -> isScheduledNight(hourOfDay, minuteOfHour, startMinute, endMinute)
        }

        fun resolveNow(context: Context, systemUiMode: Int): Boolean? {
            val policy = AirPlayPersistence.loadNightModePolicy(context)
            return when (policy) {
                ALWAYS_DARK -> true
                ALWAYS_LIGHT -> false
                FOLLOW_SYSTEM -> nightModeOrNull(systemUiMode)
                AUTO_TIME -> {
                    val (hour, minute) = PhoneSyncedClock.localHourMinute(context)
                    val start = AirPlayPersistence.loadNightModeStartMinute(context)
                    val end = AirPlayPersistence.loadNightModeEndMinute(context)
                    isScheduledNight(hour, minute, start, end)
                }
            }
        }
    }
}
