package com.shilapi.xcertplay.iap2.message

import com.shilapi.xcertplay.iap2.body.Iap2BodyReader
import com.shilapi.xcertplay.iap2.catalog.Iap2Endpoints
import com.shilapi.xcertplay.iap2.wire.Iap2Frame

/**
 * Decoded iAP2 DeviceTimeUpdate (0x4e0b) sent by the iPhone over Bluetooth or the AirPlay iAP2
 * tunnel. Offline Android 4.3/4.4 head units without NTP or cellular NITZ frequently drift or
 * reset their RTC to 1970/2014; this payload gives the app accurate wall time and timezone
 * without requiring internet access or root privileges.
 */
data class Iap2DeviceTimeUpdate(
    val secondsSinceReferenceDate: Long,
    val timeZoneOffsetMinutes: Int?,
    val daylightSavingsOffsetMinutes: Int?,
) {
    /**
     * Converts [secondsSinceReferenceDate] to UTC epoch milliseconds.
     *
     * Apple iAP2 defines field 0 relative to the CoreFoundation Reference Date (2001-01-01 UTC,
     * i.e. Unix + 978,307,200 s). Some stacks emit Unix epoch seconds directly. Both ranges are
     * disjoint for years 2016..2050, so normalizing automatically keeps the parser resilient.
     */
    fun toUtcEpochMillis(): Long? {
        val raw = secondsSinceReferenceDate
        val unixSeconds = when {
            raw in APPLE_EPOCH_MIN_SECONDS..APPLE_EPOCH_MAX_SECONDS -> raw + APPLE_REFERENCE_EPOCH_OFFSET_SECONDS
            raw in UNIX_EPOCH_MIN_SECONDS..UNIX_EPOCH_MAX_SECONDS -> raw
            else -> return null
        }
        return unixSeconds * 1_000L
    }

    /** Total local offset east of UTC in minutes, combining standard timezone and DST offsets. */
    fun totalTimezoneOffsetMinutes(): Int? {
        val base = timeZoneOffsetMinutes ?: return null
        val dst = daylightSavingsOffsetMinutes ?: 0
        val combined = base + dst
        return combined.takeIf { it in -720..840 }
    }

    companion object {
        const val APPLE_REFERENCE_EPOCH_OFFSET_SECONDS = 978_307_200L // 2001-01-01T00:00:00Z
        private const val APPLE_EPOCH_MIN_SECONDS = 473_385_600L      // 2016-01-01 relative to 2001
        private const val APPLE_EPOCH_MAX_SECONDS = 1_546_300_800L    // 2050-01-01 relative to 2001
        private const val UNIX_EPOCH_MIN_SECONDS = 1_546_300_801L     // 2019-01-01 Unix
        private const val UNIX_EPOCH_MAX_SECONDS = 4_102_444_800L     // 2100-01-01 Unix

        fun parse(frame: Iap2Frame): Iap2DeviceTimeUpdate? {
            if (frame.messageId != Iap2Endpoints.DEVICE_TIME_UPDATE.id) return null
            return runCatching {
                val reader = Iap2BodyReader.of(Iap2Endpoints.DEVICE_TIME_UPDATE, frame)
                val seconds = reader.optionalU64(0) ?: return null
                Iap2DeviceTimeUpdate(
                    secondsSinceReferenceDate = seconds,
                    timeZoneOffsetMinutes = reader.optionalI16(1),
                    daylightSavingsOffsetMinutes = reader.optionalI8(2),
                )
            }.getOrNull()
        }
    }
}
