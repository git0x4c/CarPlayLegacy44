package com.shilapi.xcertplay

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class StartupDiagnosticSnapshotTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @Before fun reset() {
        app.getSharedPreferences("diplay_startup_diagnostics", Context.MODE_PRIVATE).edit().clear().commit()
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
        AirPlayPersistence.saveSilentBackgroundConnect(app, false)
        DiPlayPreferences.saveAutoConnect(app, false)
    }

    @Test fun disabledBootIsRecordedWithoutLaunchingOrChangingTheSetting() {
        var launched = false
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launched = true }
        }
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertFalse(launched)
        assertFalse(AirPlayPersistence.loadAutoStartOnBoot(app))
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("launchEnabledAtBoot=false launchResult=disabled"))
    }

    @Test fun successfulLaunchMeansAnActivityRequestAndRetainsTheExistingFlags() {
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        var launch: Intent? = null
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launch = intent }
        }
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(
            com.shilapi.xcertplay.legacy.LegacyHomeActivity::class.java.name,
            launch!!.component!!.className,
        )
        assertTrue(launch!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("launchResult=startActivity-returned"))
    }

    @Test fun launchFailureRecordsOnlyItsClassAndASecondBootReplacesOldEvidence() {
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { throw SecurityException("Jane's phone token=private-data") }
        }
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        val failed = StartupDiagnosticSnapshot.report(app)
        assertTrue(failed.contains("launchResult=failed failureClass=SecurityException"))
        assertFalse(failed.contains("Jane")); assertFalse(failed.contains("private-data"))
        assertNotNull(DiagnosticRedactor.redact(failed))
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
        // The next cold boot is minutes later; clear the launch window so the debounce below
        // does not turn this into a "duplicate" instead of a fresh boot.
        app.getSharedPreferences("diplay_startup_diagnostics", Context.MODE_PRIVATE).edit()
            .remove("launchAt").commit()
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("launchResult=disabled failureClass=none"))
    }

    @Test fun vendorQuickBootActionLaunchesAndASecondOneInsideTheWindowIsOnlyRecorded() {
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        var launches = 0
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += 1 }
        }
        BootReceiver().onReceive(context, Intent("android.intent.action.QUICKBOOT_POWERON"))
        assertEquals(1, launches)
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("source=quickboot"))
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals("a duplicate boot must not launch the app twice", 1, launches)
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("duplicateBoots=1"))
    }

    @Test fun unrelatedBroadcastsDoNotCreateOrOverwriteBootEvidence() {
        BootReceiver().onReceive(app, Intent("custom.intent.token=secret"))
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("received=false"))
    }

    @Test fun bootWithAutoConnectAndVisibleModeLaunchesHomeActivity() {
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        DiPlayPreferences.saveAutoConnect(app, true)
        AirPlayPersistence.saveSilentBackgroundConnect(app, false)
        var launch: Intent? = null
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launch = intent }
        }
        BootReceiver().onReceive(context, Intent("com.mediatek.intent.action.QUICKBOOT_POWERON"))
        assertEquals(
            com.shilapi.xcertplay.legacy.LegacyHomeActivity::class.java.name,
            launch!!.component!!.className,
        )
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("source=quickboot"))
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("launchResult=startActivity-returned"))
    }

    @Test fun bootWithExplicitSilentModeStartsServiceAndRecordsDistinctResult() {
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        DiPlayPreferences.saveAutoConnect(app, true)
        AirPlayPersistence.saveSilentBackgroundConnect(app, true)
        var startedService: Intent? = null
        var startedActivity = false
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { startedActivity = true }
            override fun startService(service: Intent): android.content.ComponentName? {
                startedService = service
                return service.component
            }
            override fun startForegroundService(service: Intent): android.content.ComponentName? {
                startedService = service
                return service.component
            }
        }
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertFalse(startedActivity)
        assertEquals(DiPlaySessionService.ACTION_SILENT_CONNECT, startedService?.action)
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("launchResult=silent-service-started"))
    }

    @Test fun rtcResetAcrossNewKernelBootDoesNotFalselyDebounce() {
        StartupDiagnosticSnapshot.received(
            context = app,
            launchEnabled = true,
            source = "boot",
            nowWallMs = 15_000L,
            nowElapsedMs = 15_000L,
            currentBootId = "boot-uuid-1",
        )
        // Same kernel boot within 30s -> debounced.
        assertTrue(
            StartupDiagnosticSnapshot.launchedRecently(
                context = app,
                now = 20_000L,
                windowMillis = 30_000L,
                nowElapsedMs = 20_000L,
                currentBootId = "boot-uuid-1",
            ),
        )
        // Next cold boot with RTC reset back to 1970 (16_000ms) -> new bootId -> NOT debounced.
        assertFalse(
            StartupDiagnosticSnapshot.launchedRecently(
                context = app,
                now = 16_000L,
                windowMillis = 30_000L,
                nowElapsedMs = 16_000L,
                currentBootId = "boot-uuid-2",
            ),
        )
        // Even without bootId, monotonic clock reset across reboot -> NOT debounced.
        assertFalse(
            StartupDiagnosticSnapshot.launchedRecently(
                context = app,
                now = 16_000L,
                windowMillis = 30_000L,
                nowElapsedMs = 12_000L,
                currentBootId = null,
            ),
        )
    }
}
