package com.shilapi.xcertplay

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import java.io.File

/** Only the latest received boot event and launch result; no Intent extras or device identifiers. */
internal object StartupDiagnosticSnapshot {
    private const val PREFS = "diplay_startup_diagnostics"

    /** Same-boot debounce inside [windowMillis]; immune to RTC resets across cold reboots. */
    fun launchedRecently(
        context: Context,
        now: Long,
        windowMillis: Long,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        currentBootId: String? = readBootId(context),
    ): Boolean = runCatching {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong("launchAt", 0L)
        if (last == 0L) return@runCatching false
        val savedBootId = prefs.getString("bootId", null)
        if (currentBootId != null && savedBootId != null && currentBootId != savedBootId) {
            return@runCatching false
        }
        val savedElapsed = prefs.getLong("launchElapsedMs", -1L)
        if (savedElapsed >= 0L) {
            if (nowElapsedMs < savedElapsed) return@runCatching false
            if (nowElapsedMs - savedElapsed >= windowMillis) return@runCatching false
        }
        now - last in 0 until windowMillis
    }.getOrDefault(false)

    fun received(
        context: Context,
        launchEnabled: Boolean,
        source: String = "boot",
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        currentBootId: String? = readBootId(context),
    ) {
        runCatching {
            val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong("receivedAt", nowWallMs)
                .putLong("launchAt", nowWallMs)
                .putLong("launchElapsedMs", nowElapsedMs)
                .putBoolean("launchEnabled", launchEnabled)
                .putString("source", source)
                .putInt("duplicates", 0)
                .putString("launchResult", if (launchEnabled) "pending" else "disabled")
                .remove("failureClass")
            if (currentBootId != null) {
                editor.putString("bootId", currentBootId)
            } else {
                editor.remove("bootId")
            }
            editor.apply()
        }
    }

    /** A second boot broadcast within the debounce window: recorded, not launched again. */
    fun duplicate(context: Context, source: String) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit()
                .putInt("duplicates", prefs.getInt("duplicates", 0) + 1)
                .putString("duplicateSource", source)
                .apply()
        }
    }

    fun launchResult(
        context: Context,
        failure: RuntimeException? = null,
        resultLabel: String = "startActivity-returned",
    ) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("launchResult", if (failure == null) resultLabel else "failed")
                .putString("failureClass", failure?.javaClass?.simpleName?.take(80)
                    ?.replace(Regex("[^A-Za-z0-9_$]"), "?")).apply()
        }
    }

    private fun readBootId(context: Context): String? {
        runCatching {
            val file = File("/proc/sys/kernel/random/boot_id")
            if (file.canRead()) {
                val id = file.readText().trim()
                if (id.isNotEmpty()) return id
            }
        }
        if (Build.VERSION.SDK_INT >= 24) {
            runCatching {
                val count = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                if (count >= 0) return "boot-$count"
            }
        }
        return null
    }

    fun report(context: Context): String = runCatching {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val receivedAt = prefs.getLong("receivedAt", 0)
        if (receivedAt == 0L) {
            "Boot diagnostics received=false; no boot delivery has been recorded by this version."
        } else {
            "Boot diagnostics received=true receivedAtEpochMs=$receivedAt " +
                "source=${prefs.getString("source", "boot")} " +
                "duplicateBoots=${prefs.getInt("duplicates", 0)} " +
                "launchEnabledAtBoot=${prefs.getBoolean("launchEnabled", false)} " +
                "launchResult=${prefs.getString("launchResult", "unknown")} " +
                "failureClass=${prefs.getString("failureClass", "none") ?: "none"}; " +
                "startActivity-returned does not prove the OEM displayed the app."
        }
    }.getOrDefault("Boot diagnostics unavailable.")
}
