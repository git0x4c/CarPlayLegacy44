package com.shilapi.xcertplay

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.io.File

/**
 * Stable per-kernel-boot identifier used to prevent RTC resets on offline Android 4.3/4.4 head
 * units from corrupting boot debounce, manual-disconnect pause timers, or synced-clock anchors.
 */
internal object BootIdentity {
    fun readBootId(context: Context): String? {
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
}
