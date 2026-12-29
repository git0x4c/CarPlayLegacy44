package com.shilapi.xcertplay.iap2

import com.shilapi.xcertplay.iap2.catalog.Iap2Endpoints
import com.shilapi.xcertplay.iap2.message.Iap2DeviceTimeUpdate
import com.shilapi.xcertplay.iap2.message.Iap2Messages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class Iap2DeviceTimeUpdateTest {
    @Test
    fun parsesAppleReferenceDateAndTimezoneOffset() {
        // 2026-12-30T00:00:00Z = 1_798_588_800 Unix -> 820_281_600 since 2001-01-01
        val unixSec = 1_798_588_800L
        val appleSec = unixSec - Iap2DeviceTimeUpdate.APPLE_REFERENCE_EPOCH_OFFSET_SECONDS
        val frame = Iap2Messages.build(Iap2Endpoints.DEVICE_TIME_UPDATE) {
            u64(0, appleSec)
            i16(1, 480) // UTC+8
            i8(2, 0)
        }
        val parsed = Iap2DeviceTimeUpdate.parse(frame)
        assertNotNull(parsed)
        assertEquals(unixSec * 1_000L, parsed!!.toUtcEpochMillis())
        assertEquals(480, parsed.totalTimezoneOffsetMinutes())
    }

    @Test
    fun acceptsUnixEpochDirectlyAndCombinesDstOffset() {
        val unixSec = 1_798_588_800L
        val frame = Iap2Messages.build(Iap2Endpoints.DEVICE_TIME_UPDATE) {
            u64(0, unixSec)
            i16(1, -300) // EST
            i8(2, 60)    // EDT +60m
        }
        val parsed = Iap2DeviceTimeUpdate.parse(frame)
        assertNotNull(parsed)
        assertEquals(unixSec * 1_000L, parsed!!.toUtcEpochMillis())
        assertEquals(-240, parsed.totalTimezoneOffsetMinutes())
    }

    @Test
    fun rejectsImplausibleZeroTimestampAndWrongMessageId() {
        val zeroFrame = Iap2Messages.build(Iap2Endpoints.DEVICE_TIME_UPDATE) {
            u64(0, 0L)
        }
        val parsed = Iap2DeviceTimeUpdate.parse(zeroFrame)
        assertNotNull(parsed)
        assertNull(parsed!!.toUtcEpochMillis())

        val otherFrame = Iap2Messages.build(Iap2Endpoints.DEVICE_LANGUAGE_UPDATE) {
            string(0, "zh")
        }
        assertNull(Iap2DeviceTimeUpdate.parse(otherFrame))
    }
}
