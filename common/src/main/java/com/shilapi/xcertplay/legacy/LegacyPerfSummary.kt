package com.shilapi.xcertplay.legacy

import android.content.Context
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.PhoneSyncedClock
import com.shilapi.xcertplay.SessionLogFile
import com.shilapi.xcertplay.airplay.AirPlayCrypto
import java.io.File
import java.util.Locale

/**
 * In-car performance health summary parsed directly from the local diagnostic logs so drivers on
 * offline head units can inspect CPU, heap, video fps/recoveries, NEON acceleration, and startup
 * timing without plugging a U-disk into a PC.
 */
internal object LegacyPerfSummary {
    data class Metrics(
        val chachaEngine: String,
        val lastColdStartMs: Long?,
        val avgCpuPct: Double?,
        val peakCpuPct: Double?,
        val peakHeapUsedMb: Long?,
        val heapMaxMb: Long?,
        val totalGcDelta: Int,
        val lastVideoFps: Double?,
        val videoRecoveries: Int,
        val sysSamples: Int,
    )

    private val CPU_REGEX = Regex("""appCpuPct=([0-9]+(?:\.[0-9]+)?)""")
    private val HEAP_USED_REGEX = Regex("""heapUsedMb=(\d+)""")
    private val HEAP_MAX_REGEX = Regex("""heapMaxMb=(\d+)""")
    private val GC_DELTA_REGEX = Regex("""gcDelta=(\d+)""")
    private val FIRST_FRAME_TIMING_REGEX = Regex("""WIRELESS_TIMING\b.*\bstage=first-frame\b.*\belapsedMs=(\d+)""")
    private val FPS_REGEX = Regex("""rendered=(\d+)""")
    private val RECOVERY_REGEX = Regex("""recovery:|video decoder output stalled""")

    fun parseLines(lines: Sequence<String>, chachaEngine: String = AirPlayCrypto.chachaImplementation): Metrics {
        var lastColdStartMs: Long? = null
        var cpuSum = 0.0
        var cpuCount = 0
        var peakCpu: Double? = null
        var peakHeap: Long? = null
        var heapMax: Long? = null
        var gcSum = 0
        var lastFps: Double? = null
        var recoveries = 0

        for (line in lines) {
            if (line.contains("WIRELESS_TIMING")) {
                FIRST_FRAME_TIMING_REGEX.find(line)?.groupValues?.get(1)?.toLongOrNull()?.let {
                    lastColdStartMs = it
                }
            }
            if (line.contains("PERF sys")) {
                CPU_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.let { cpu ->
                    cpuSum += cpu
                    cpuCount++
                    peakCpu = if (peakCpu == null) cpu else maxOf(peakCpu!!, cpu)
                }
                HEAP_USED_REGEX.find(line)?.groupValues?.get(1)?.toLongOrNull()?.let { used ->
                    peakHeap = if (peakHeap == null) used else maxOf(peakHeap!!, used)
                }
                HEAP_MAX_REGEX.find(line)?.groupValues?.get(1)?.toLongOrNull()?.let { max ->
                    heapMax = max
                }
                GC_DELTA_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { gc ->
                    gcSum += gc
                }
            }
            if (line.contains("PERF video") || line.contains("video stats")) {
                // VideoStats reports rendered frame counts over its 5s interval.
                FPS_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.let { rendered ->
                    if (rendered > 0.0) lastFps = rendered / 5.0
                }
            }
            if (RECOVERY_REGEX.containsMatchIn(line)) {
                recoveries++
            }
        }
        return Metrics(
            chachaEngine = chachaEngine,
            lastColdStartMs = lastColdStartMs,
            avgCpuPct = if (cpuCount > 0) cpuSum / cpuCount else null,
            peakCpuPct = peakCpu,
            peakHeapUsedMb = peakHeap,
            heapMaxMb = heapMax,
            totalGcDelta = gcSum,
            lastVideoFps = lastFps,
            videoRecoveries = recoveries,
            sysSamples = cpuCount,
        )
    }

    fun buildReport(context: Context): String {
        val logDir = File(context.filesDir, "logs")
        val candidateFiles = listOf("previous.log", "diplay.log")
            .map { File(logDir, it) }
            .filter { it.isFile }
        val allLines = mutableListOf<String>()
        for (f in candidateFiles) {
            runCatching { f.useLines { seq -> seq.forEach { allLines += it } } }
        }
        val m = parseLines(allLines.asSequence())
        val clock = PhoneSyncedClock.snapshot(context)
        val storage = OfflineConfigBackup.inspectStorageHealth(context)
        val carBtAudio = AirPlayPersistence.loadCarBluetoothAudio(context)
        val scale = AirPlayPersistence.loadDisplayScaleTenths(context) * 10
        val fps = AirPlayPersistence.loadFps(context)

        return buildString {
            appendLine("=== CarPlayLegacy44 车机性能体检 ===")
            appendLine("加解密加速：${m.chachaEngine}")
            appendLine("当前显示配置：分辨率 $scale% · ${fps}fps · 蓝牙音源=${if (carBtAudio) "开启" else "关闭"}")
            appendLine(
                "最近冷启动首帧：${m.lastColdStartMs?.let { String.format(Locale.US, "%.1f 秒", it / 1000.0) } ?: "暂无记录（连通一次后生成）"}",
            )
            if (m.sysSamples > 0) {
                appendLine(
                    "CPU 占用：均值 ${String.format(Locale.US, "%.1f", m.avgCpuPct ?: 0.0)}% · 峰值 ${String.format(Locale.US, "%.1f", m.peakCpuPct ?: 0.0)}%（采样 ${m.sysSamples} 次）",
                )
                appendLine("Dalvik 堆内存峰值：${m.peakHeapUsedMb ?: 0} MB / ${m.heapMaxMb ?: 0} MB · 期间 GC 次数：${m.totalGcDelta}")
            } else {
                appendLine("CPU / 内存采样：暂无记录（投屏运行超过 10 秒后自动采集）")
            }
            appendLine(
                "视频流状态：最近约 ${m.lastVideoFps?.let { String.format(Locale.US, "%.1f fps", it) } ?: "暂无"} · 解码恢复次数：${m.videoRecoveries}",
            )
            appendLine(
                "离线时钟：${if (clock.calibrated) "已校准（来源 ${clock.source}，当前 ${clock.formatLocal("HH:mm:ss")}）" else if (clock.systemClockSuspect) "未校准且系统时钟疑似异常" else "跟随系统"}",
            )
            appendLine(
                "存储占用：日志 ${storage.logBytes / 1024} KB（${storage.logFileCount} 个）· 安装包缓存 ${storage.apkCacheBytes / 1024} KB · 内部可用 ${storage.internalFreeBytes / (1024 * 1024)} MB",
            )
            appendLine()
            appendLine("=== 调优建议 ===")
            val tips = mutableListOf<String>()
            if (m.peakCpuPct != null && m.peakCpuPct >= 65.0 && !carBtAudio) {
                tips += "• 检测到 CPU 负载偏高，建议开启「声音走车机蓝牙（仅画面与触控）」以大幅减轻老车机负载。"
            }
            if (m.videoRecoveries >= 2 && (scale > 80 || fps > 30)) {
                tips += "• 检测到多次视频解码恢复，建议将分辨率降至 80% 并将帧率保持 30 fps。"
            }
            if (clock.systemClockSuspect && !clock.calibrated) {
                tips += "• 检测到断网车机时钟疑似归零，连接一次 CarPlay 或使用手机扫码助手即可自动校时。"
            }
            if (storage.lowStorage) {
                tips += "• 车机内部可用空间低于 32 MB，建议点击“清理日志与安装包缓存”释放空间。"
            }
            if (tips.isEmpty()) {
                append("• 当前各项指标健康，无需额外调整。")
            } else {
                append(tips.joinToString("\n"))
            }
        }
    }
}
