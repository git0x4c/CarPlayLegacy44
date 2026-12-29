package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log

/** Starts the CarPlay host after boot when the user has enabled the startup option. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        // Several head-unit firmwares (MTK quick-boot images among them) never send
        // BOOT_COMPLETED on a cold boot and use a vendor quick-boot action instead.
        if (action != Intent.ACTION_BOOT_COMPLETED && action !in QUICK_BOOT_ACTIONS) return
        val source = if (action == Intent.ACTION_BOOT_COMPLETED) "boot" else "quickboot"
        if (StartupDiagnosticSnapshot.launchedRecently(context, System.currentTimeMillis(), LAUNCH_DEBOUNCE_MILLIS)) {
            StartupDiagnosticSnapshot.duplicate(context, source)
            return
        }
        val launchEnabled = AirPlayPersistence.loadAutoStartOnBoot(context)
        StartupDiagnosticSnapshot.received(context, launchEnabled, source)
        if (!launchEnabled) return

        val delaySeconds = AirPlayPersistence.loadBootStartDelaySeconds(context)
            .coerceIn(0, MAX_SAFE_RECEIVER_DELAY_SECONDS)
        if (delaySeconds <= 0) {
            dispatchBootLaunch(context)
            return
        }

        // Delay launch on slow-booting Android 4.4 head units so OEM launcher, BT, and Wi-Fi
        // drivers finish initializing before CarPlayLegacy44 comes to foreground.
        val pending = runCatching { goAsync() }.getOrNull()
        val appContext = context.applicationContext ?: context
        if (pending == null) {
            dispatchBootLaunch(appContext)
            return
        }
        StartupDiagnosticSnapshot.launchResult(appContext, resultLabel = "delayed-${delaySeconds}s")
        Handler(Looper.getMainLooper()).postDelayed(
            {
                try {
                    dispatchBootLaunch(appContext)
                } finally {
                    runCatching { pending.finish() }
                }
            },
            delaySeconds * 1_000L,
        )
    }

    private fun dispatchBootLaunch(context: Context) {
        if (DiPlayPreferences.autoConnect(context) &&
            AirPlayPersistence.loadSilentBackgroundConnect(context)
        ) {
            try {
                DiPlaySessionService.startSilentConnect(context)
                StartupDiagnosticSnapshot.launchResult(context, resultLabel = "silent-service-started")
            } catch (error: RuntimeException) {
                StartupDiagnosticSnapshot.launchResult(context, failure = error)
                Log.w(TAG, "Boot silent connect could not start DiPlaySessionService", error)
            }
            return
        }

        val launch = Intent(context, com.shilapi.xcertplay.legacy.LegacyHomeActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        try {
            context.startActivity(launch)
            StartupDiagnosticSnapshot.launchResult(context)
        } catch (error: RuntimeException) {
            StartupDiagnosticSnapshot.launchResult(context, error)
            Log.w(TAG, "Boot auto-start could not launch LegacyHomeActivity", error)
        }
    }

    private companion object {
        const val TAG = "xcertplay-boot"
        const val LAUNCH_DEBOUNCE_MILLIS = 30_000L
        const val MAX_SAFE_RECEIVER_DELAY_SECONDS = 8
        val QUICK_BOOT_ACTIONS = setOf(
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            "com.mediatek.intent.action.QUICKBOOT_POWERON",
            "com.android.quickboot.action.BOOT_COMPLETED",
        )
    }
}
