package com.shilapi.xcertplay.legacy

import android.view.KeyEvent
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.NightModePolicy
import com.shilapi.xcertplay.PhoneSyncedClock
import com.shilapi.xcertplay.airplay.CarPlaySize
import com.shilapi.xcertplay.compat.CharsetsCompat
import com.shilapi.xcertplay.network.CarHotspotFailure
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class OfflineFeaturesTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        PhoneSyncedClock.resetForTest(app)
        SteeringKeyMap.clearAll(app)
        DiPlayPreferences.clearManualDisconnectPause(app)
    }

    @After
    fun tearDown() {
        PhoneSyncedClock.resetForTest(app)
        SteeringKeyMap.clearAll(app)
    }

    @Test
    fun manualDisconnectPauseSurvivesRtcResetTo1970WithoutPermanentLockout() {
        // User disconnected in 2026 during boot-1
        val wall2026 = 1_798_600_000_000L
        DiPlayPreferences.pauseManualDisconnect(
            context = app,
            durationMillis = 10 * 60_000L,
            nowWallMs = wall2026,
            nowElapsedMs = 100_000L,
            currentBootId = "boot-1",
        )
        // Still paused 2 minutes later in the same boot, even if wall clock jumped to 1970
        assertTrue(
            DiPlayPreferences.isManualDisconnectPaused(
                context = app,
                nowWallMs = 5_000L,
                nowElapsedMs = 220_000L,
                currentBootId = "boot-1",
            ),
        )
        // Expired after 11 minutes in the same boot
        assertFalse(
            DiPlayPreferences.isManualDisconnectPaused(
                context = app,
                nowWallMs = 5_000L,
                nowElapsedMs = 760_000L,
                currentBootId = "boot-1",
            ),
        )
        // Across a cold reboot (boot-2) with RTC reset to 1970 -> NOT paused
        assertFalse(
            DiPlayPreferences.isManualDisconnectPaused(
                context = app,
                nowWallMs = 5_000L,
                nowElapsedMs = 15_000L,
                currentBootId = "boot-2",
            ),
        )
        // Legacy wall-only pause from older app version before RTC reset back to 1970 -> NOT locked forever
        DiPlayPreferences.saveManualDisconnectPausedUntil(app, wall2026 + 600_000L)
        assertFalse(DiPlayPreferences.isManualDisconnectPaused(app, nowWallMs = 10_000L))
        assertTrue(AutoConnectPause.mayRetryTwoTier(10_000L, wall2026 + 600_000L, 0L, 0, true))
    }

    @Test
    fun trustedMultiIphoneListPersistsDeduplicatesAndMatches() {
        DiPlayPreferences.saveTrustedPhones(
            app,
            listOf(
                DiPlayPreferences.TrustedPhone("AA:BB:CC:DD:EE:01", "Alice iPhone"),
                DiPlayPreferences.TrustedPhone("aa:bb:cc:dd:ee:01", "Duplicate"),
                DiPlayPreferences.TrustedPhone("AA:BB:CC:DD:EE:02", "Bob iPhone"),
            ),
        )
        val loaded = DiPlayPreferences.trustedPhones(app)
        assertEquals(2, loaded.size)
        assertTrue(DiPlayPreferences.isTrustedPhone(app, "aa:bb:cc:dd:ee:02"))
        assertFalse(DiPlayPreferences.isTrustedPhone(app, "11:22:33:44:55:66"))
        assertEquals("AA:BB:CC:DD:EE:01", DiPlayPreferences.phoneAddress(app))
    }

    @Test
    fun staticIpGuideComputesNonCollidingClientIpAndMasks() {
        val defaultRec = StaticIpGuideCalculator.recommend(null)
        assertFalse(defaultRec.detectedLive)
        assertEquals("192.168.43.66", defaultRec.suggestedIphoneIp)
        assertEquals("255.255.255.0", defaultRec.subnetMask)

        val liveRec = StaticIpGuideCalculator.recommend("192.168.49.1", prefixLength = 24, interfaceName = "p2p0")
        assertTrue(liveRec.detectedLive)
        assertEquals("192.168.49.66", liveRec.suggestedIphoneIp)
        assertEquals("255.255.255.0", liveRec.subnetMask)

        val collideRec = StaticIpGuideCalculator.recommend("10.0.0.66", prefixLength = 16, interfaceName = "ap0")
        assertEquals("10.0.0.68", collideRec.suggestedIphoneIp)
        assertEquals("255.255.0.0", collideRec.subnetMask)
    }

    @Test
    fun offlineQrCodeProducesValidStructureAcrossVersions() {
        val shortQr = OfflineQrCode.encode("http://192.168.43.1")
        assertEquals(2, shortQr.version)
        assertEquals(25, shortQr.size)
        // Top-left finder corners are dark
        assertTrue(shortQr.get(0, 0))
        assertTrue(shortQr.get(3, 3))
        assertFalse(shortQr.get(1, 1))
        // Fixed dark module at (8, size - 8)
        assertTrue(shortQr.get(8, shortQr.size - 8))

        val lanUrlQr = OfflineQrCode.encode("http://192.168.43.1:18440/?pin=4829")
        assertEquals(3, lanUrlQr.version)
        assertEquals(29, lanUrlQr.size)
        assertTrue(lanUrlQr.get(8, lanUrlQr.size - 8))
        // Alignment center at (22, 22) for Version 3 is dark
        assertTrue(lanUrlQr.get(22, 22))
    }

    @Test
    fun lanCompanionServerServesReportSyncsClockAndValidatesApkUpload() {
        val tempDir = File(app.cacheDir, "test-lan-apk-${System.nanoTime()}").apply { mkdirs() }
        var uploaded: OfflineLanCompanionServer.UploadedApk? = null
        val server = OfflineLanCompanionServer(
            context = app,
            bindAddress = InetAddress.getLoopbackAddress(),
            preferredPort = 0,
            pin = "4321",
            reportProvider = { "CarPlayLegacy44 redacted test report" },
            apkOutputDir = tempDir,
            onApkUploaded = { uploaded = it },
        )
        try {
            val port = server.start()
            val base = "http://127.0.0.1:$port"

            // 1. Landing page renders without config editor or icon upload
            val landing = httpGet("$base/?pin=4321")
            assertEquals(200, landing.first)
            assertTrue(landing.second.contains("下载诊断报告"))
            assertTrue(landing.second.contains("推送新版 APK"))
            assertFalse(landing.second.contains("车标"))

            // 2. Wrong PIN is rejected
            assertEquals(403, httpGet("$base/report.txt?pin=9999").first)

            // 3. Valid PIN downloads redacted report
            val report = httpGet("$base/report.txt?pin=4321")
            assertEquals(200, report.first)
            assertEquals("CarPlayLegacy44 redacted test report", report.second)

            // 4. Sync time updates PhoneSyncedClock
            val syncUtc = 1_798_635_600_000L
            val syncResp = httpPost(
                "$base/sync-time?pin=4321",
                "utcMs=$syncUtc&tzMin=480".toByteArray(CharsetsCompat.UTF_8),
                "application/x-www-form-urlencoded",
            )
            assertEquals(200, syncResp.first)
            assertTrue(PhoneSyncedClock.snapshot(app).calibrated)

            // 5. Invalid (non-ZIP) APK upload is rejected
            val badApk = httpPost(
                "$base/upload-apk?pin=4321&name=bad.apk",
                "not a zip file".toByteArray(CharsetsCompat.UTF_8),
                "application/octet-stream",
            )
            assertEquals(400, badApk.first)
            assertNull(uploaded)

            // 6. Valid ZIP magic + mismatched SHA-256 is rejected
            val fakeApkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00, 0x01, 0x02)
            val wrongSha = "0".repeat(64)
            val mismatchResp = httpPost(
                "$base/upload-apk?pin=4321&name=update.apk&sha256=$wrongSha",
                fakeApkBytes,
                "application/octet-stream",
            )
            assertEquals(400, mismatchResp.first)
            assertNull(uploaded)

            // 7. Valid ZIP magic + matching SHA-256 succeeds and invokes callback
            val expectedSha = MessageDigest.getInstance("SHA-256").digest(fakeApkBytes)
                .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            val goodResp = httpPost(
                "$base/upload-apk?pin=4321&name=CarPlayLegacy44-0.1.9.apk&sha256=$expectedSha",
                fakeApkBytes,
                "application/octet-stream",
            )
            assertEquals(200, goodResp.first)
            assertNotNull(uploaded)
            assertEquals(expectedSha, uploaded!!.sha256)
            assertEquals(true, uploaded!!.checksumMatched)
            assertTrue(uploaded!!.file.isFile)
        } finally {
            server.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun steeringKeyMapLearnsReassignsAndClearsCleanly() {
        SteeringKeyMap.setKeyCode(app, SteeringKeyMap.Action.SIRI, 304)
        SteeringKeyMap.setKeyCode(app, SteeringKeyMap.Action.NEXT, KeyEvent.KEYCODE_MEDIA_NEXT)
        assertEquals(SteeringKeyMap.Action.SIRI, SteeringKeyMap.actionForKeyCode(app, 304))
        assertEquals(SteeringKeyMap.Action.NEXT, SteeringKeyMap.actionForKeyCode(app, KeyEvent.KEYCODE_MEDIA_NEXT))

        // Rebinding 304 to HOME removes it from SIRI
        SteeringKeyMap.setKeyCode(app, SteeringKeyMap.Action.HOME, 304)
        assertEquals(KeyEvent.KEYCODE_UNKNOWN, SteeringKeyMap.getKeyCode(app, SteeringKeyMap.Action.SIRI))
        assertEquals(SteeringKeyMap.Action.HOME, SteeringKeyMap.actionForKeyCode(app, 304))

        SteeringKeyMap.clearAll(app)
        assertTrue(SteeringKeyMap.allBindings(app).isEmpty())
    }

    @Test
    fun offlineConfigBackupRoundTripsRedactedAndFullConfigs() {
        AirPlayPersistence.saveDisplayScaleTenths(app, 8)
        AirPlayPersistence.saveWidthPhysicalMm(app, CarPlaySize.LARGE.widthMillimeters)
        AirPlayPersistence.saveFps(app, 60)
        AirPlayPersistence.saveOemLabel(app, "吉利")
        AirPlayPersistence.saveNightModeStartMinute(app, 19 * 60)
        AirPlayPersistence.saveNightModeEndMinute(app, 7 * 60)
        AirPlayPersistence.saveBootStartDelaySeconds(app, 5)
        AirPlayPersistence.saveManualHotspotProfile(
            app, "CarAP", "secret1234", ManualHotspotSecurity.WPA2, ManualHotspotBand.GHZ_5, 36,
        )
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.WIFI_P2P)
        SteeringKeyMap.setKeyCode(app, SteeringKeyMap.Action.SIRI, 304)

        val redactedJson = OfflineConfigBackup.exportJson(app, includeHotspotSecret = false)
        assertFalse(redactedJson.contains("secret1234"))
        val fullJson = OfflineConfigBackup.exportJson(app, includeHotspotSecret = true)
        assertTrue(fullJson.contains("secret1234"))

        // Mutate settings and restore from full backup
        AirPlayPersistence.saveDisplayScaleTenths(app, 10)
        AirPlayPersistence.saveOemLabel(app, "车机")
        AirPlayPersistence.saveBootStartDelaySeconds(app, 0)
        AirPlayPersistence.saveManualHotspotSsid(app, "")
        AirPlayPersistence.saveManualHotspotPassphrase(app, "")
        SteeringKeyMap.clearAll(app)

        val summary = OfflineConfigBackup.importJson(app, fullJson)
        assertTrue(summary.appliedFields >= 10)
        assertTrue(summary.restoredHotspotCredentials)
        assertEquals(1, summary.restoredSteeringKeys)
        assertEquals(8, AirPlayPersistence.loadDisplayScaleTenths(app))
        assertEquals(CarPlaySize.LARGE.widthMillimeters, AirPlayPersistence.loadWidthPhysicalMm(app))
        assertEquals("吉利", AirPlayPersistence.loadOemLabel(app))
        assertEquals(5, AirPlayPersistence.loadBootStartDelaySeconds(app))
        assertEquals("CarAP", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals("secret1234", AirPlayPersistence.loadManualHotspotPassphrase(app))
        assertEquals(304, SteeringKeyMap.getKeyCode(app, SteeringKeyMap.Action.SIRI))
    }

    @Test
    fun perfSummaryParsesTelemetryAndErrorCopyCoversAllHotspotFailures() {
        val sampleLines = sequenceOf(
            "WIRELESS_TIMING stage=hotspot-ready elapsedMs=800",
            "WIRELESS_TIMING stage=first-frame elapsedMs=4200",
            "PERF sys heapUsedMb=24 heapMaxMb=128 gcDelta=1 appCpuPct=32.5 cores=4",
            "PERF sys heapUsedMb=28 heapMaxMb=128 gcDelta=2 appCpuPct=47.5 cores=4",
            "PERF video rendered=150 dropped=0",
            "recovery: video decoder output stalled; waiting for keyframe",
        )
        val parsed = LegacyPerfSummary.parseLines(sampleLines, chachaEngine = "jni-neon-chacha20")
        assertEquals(4200L, parsed.lastColdStartMs)
        assertEquals(40.0, parsed.avgCpuPct!!, 0.01)
        assertEquals(47.5, parsed.peakCpuPct!!, 0.01)
        assertEquals(28L, parsed.peakHeapUsedMb)
        assertEquals(3, parsed.totalGcDelta)
        assertEquals(30.0, parsed.lastVideoFps!!, 0.01)
        assertEquals(1, parsed.videoRecoveries)

        for (failure in CarHotspotFailure.values()) {
            val explained = LegacyErrorCopy.forHotspotFailure(failure)
            assertTrue("summary must be non-empty for $failure", explained.summary.isNotBlank())
            assertTrue("suggestion must be non-empty for $failure", explained.suggestion.isNotBlank())
        }
    }

    private fun httpGet(url: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.use { it.readBytes().toString(CharsetsCompat.UTF_8) }.orEmpty()
        conn.disconnect()
        return code to body
    }

    private fun httpPost(url: String, body: ByteArray, contentType: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        conn.setRequestProperty("Content-Type", contentType)
        conn.setFixedLengthStreamingMode(body.size)
        conn.outputStream.use { it.write(body) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val resp = stream?.use { it.readBytes().toString(CharsetsCompat.UTF_8) }.orEmpty()
        conn.disconnect()
        return code to resp
    }
}
