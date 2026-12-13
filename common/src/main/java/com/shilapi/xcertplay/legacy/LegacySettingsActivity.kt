package com.shilapi.xcertplay.legacy

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.AutoConnectDiagnostics
import com.shilapi.xcertplay.AutoConnectSelfCheck
import com.shilapi.xcertplay.CarPlayBackgroundSession
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.DiagnosticStorageTargets
import com.shilapi.xcertplay.EXTRA_TRANSPORT_WIRELESS
import com.shilapi.xcertplay.MountedStorageBrowser
import com.shilapi.xcertplay.NightModePolicy
import com.shilapi.xcertplay.StartupDiagnosticSnapshot
import com.shilapi.xcertplay.media.GeelyAudioCapabilities
import com.shilapi.xcertplay.media.MediaAudioBuffer
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode

/**
 * CarPlayLegacy44 cockpit settings screen in native Android Views (API 18/19 safe).
 *
 * Preferences are persisted immediately. When a CarPlay session is already running and a
 * session-level parameter is modified, an inline reconnect banner lets the driver apply changes
 * in one tap without hunting for Disconnect/Connect.
 */
class LegacySettingsActivity : Activity() {
    private lateinit var reconnectBanner: View
    private lateinit var hotspotModeValue: TextView
    private lateinit var silentConnectSwitch: Switch
    private lateinit var scaleValue: TextView
    private lateinit var fpsValue: TextView
    private lateinit var nightModeValue: TextView
    private lateinit var hevcSwitch: Switch
    private lateinit var quickAssistSwitch: Switch
    private lateinit var defaultLogSwitch: Switch
    private lateinit var carBluetoothAudioSwitch: Switch
    private lateinit var bufferValue: TextView
    private var geelyRoutingSwitch: Switch? = null

    private var refreshingValues = false
    private var reconnectNeeded = false

    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "carplaylegacy44-settings").apply { isDaemon = true }
    }

    private val scales = listOf(10, 8, 6)
    private val scaleLabels = listOf("原始分辨率", "80%（更轻）", "60%（最轻）")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildContent())
    }

    override fun onResume() {
        super.onResume()
        refreshValues()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun buildContent(): View {
        val horizontalPad = dp(if (resources.configuration.screenWidthDp >= 900) 28 else 18)
        val verticalPad = dp(if (resources.configuration.screenWidthDp >= 900) 20 else 14)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(horizontalPad, verticalPad, horizontalPad, verticalPad)
            setBackgroundColor(LegacyUiTheme.BG)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(text("设置", 26, LegacyUiTheme.TEXT, bold = true))
        titleCol.addView(text("实时保存 · 适配旧车机触控", 13, LegacyUiTheme.MUTED), marginTop(2))
        header.addView(titleCol, LinearLayout.LayoutParams(0, WRAP, 1f))
        header.addView(headerButton("返回") { finish() }, LinearLayout.LayoutParams(dp(100), dp(44)))
        root.addView(header)

        reconnectBanner = buildReconnectBanner()
        root.addView(reconnectBanner, marginTop(14))

        val leftCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val rightCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // ---- Card 1: 连接与自动化 ----
        val connectCard = cardContainer("连接与自动化")
        hotspotModeValue = valueRow(connectCard, "热点方式", first = true) {
            val modes = listOf(WirelessHotspotMode.MANUAL, WirelessHotspotMode.WIFI_P2P)
            val labels = listOf("车机原厂热点", "本地直连（不接管手机流量）")
            val current = modes.indexOf(AirPlayPersistence.loadWirelessHotspotMode(this)).coerceAtLeast(0)
            choose("热点方式", labels, current) { index ->
                AirPlayPersistence.saveWirelessHotspotMode(this, modes[index])
                markReconnectNeeded()
                refreshValues()
            }
        }
        connectCard.addView(
            caption(
                "本地直连：用 Wi-Fi Direct 组直连手机，手机可继续使用移动数据；部分旧车机固件不支持建组，失败时切回车机原厂热点。",
            ),
            marginTop(2),
        )
        silentConnectSwitch = toggleRow(connectCard, "静默后台连接（开机不弹首页）") { checked ->
            AirPlayPersistence.saveSilentBackgroundConnect(this, checked)
        }
        connectCard.addView(
            caption(
                "默认关闭：开机时打开首页并自动连接。开启后开机仅在后台静默连接、不弹出首页，待 CarPlay 连通后再切全屏。",
            ),
            marginTop(2),
        )
        leftCol.addView(connectCard)

        // ---- Card 2: 画面与显示 ----
        val displayCard = cardContainer("画面与显示")
        scaleValue = valueRow(displayCard, "分辨率", first = true) {
            val selected = scales.indexOf(AirPlayPersistence.loadDisplayScaleTenths(this)).coerceAtLeast(0)
            choose("分辨率", scaleLabels, selected) { index ->
                AirPlayPersistence.saveDisplayScaleTenths(this, scales[index])
                markReconnectNeeded()
                refreshValues()
            }
        }
        fpsValue = valueRow(displayCard, "帧率") {
            val current = if (AirPlayPersistence.loadFps(this) == 60) 1 else 0
            choose("帧率", listOf("30 fps（更省）", "60 fps（更顺）"), current) { index ->
                AirPlayPersistence.saveFps(this, if (index == 1) 60 else 30)
                markReconnectNeeded()
                refreshValues()
            }
        }
        nightModeValue = valueRow(displayCard, "日夜模式") {
            val policies = NightModePolicy.values().toList()
            val labels = policies.map { it.labelZh }
            val current = policies.indexOf(AirPlayPersistence.loadNightModePolicy(this)).coerceAtLeast(0)
            choose("日夜模式", labels, current) { index ->
                AirPlayPersistence.saveNightModePolicy(this, policies[index])
                refreshValues()
            }
        }
        hevcSwitch = toggleRow(displayCard, "HEVC 视频（更省带宽，老车机不一定支持）") { checked ->
            AirPlayPersistence.saveHevcEnabled(this, checked)
            markReconnectNeeded()
        }
        quickAssistSwitch = toggleRow(displayCard, "投屏边缘快捷浮球（回首页 / 切日夜 / 重连）") { checked ->
            AirPlayPersistence.saveQuickAssistEnabled(this, checked)
        }
        defaultLogSwitch = toggleRow(displayCard, "连接页默认展开诊断日志") { checked ->
            AirPlayPersistence.saveShowConnectionLogByDefault(this, checked)
        }
        leftCol.addView(displayCard, marginTop(14))

        // ---- Card 3: 音频与蓝牙 ----
        val audioCard = cardContainer("音频与蓝牙")
        carBluetoothAudioSwitch = toggleRow(audioCard, "声音走车机蓝牙（仅画面与触控）", first = true) { checked ->
            AirPlayPersistence.saveCarBluetoothAudio(this, checked)
            markReconnectNeeded()
        }
        audioCard.addView(
            caption(
                "开启后音频改走 iPhone 与车机原厂蓝牙（需切车机蓝牙音源），可显著降低旧车机 CPU 与网络负载。若声音从手机外放请关闭。",
            ),
            marginTop(2),
        )
        bufferValue = valueRow(audioCard, "音乐缓冲") {
            val presets = MediaAudioBuffer.presets
            val labels = presets.map { if (it == MediaAudioBuffer.DEFAULT_MILLIS) "$it ms（默认）" else "$it ms" }
            val current = presets.indexOf(AirPlayPersistence.loadMediaBufferMillis(this)).coerceAtLeast(0)
            choose("音乐缓冲", labels, current) { index ->
                AirPlayPersistence.saveMediaBufferMillis(this, presets[index])
                markReconnectNeeded()
                refreshValues()
            }
        }
        if (GeelyAudioCapabilities.detect() != null) {
            geelyRoutingSwitch = toggleRow(audioCard, "吉利原厂音频通道（热点语音/音乐分离）") { checked ->
                AirPlayPersistence.saveGeelyAudioRouting(this, checked)
                markReconnectNeeded()
            }
        }
        rightCol.addView(audioCard)

        // ---- Card 4: 诊断与日志 ----
        val diagCard = cardContainer("诊断与日志")
        diagCard.addView(
            actionButton("一键导出诊断报告（优先写到 U 盘）") { exportReport() },
            LinearLayout.LayoutParams(MATCH, dp(48)).apply { topMargin = dp(10) },
        )
        val diagRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        diagRow.addView(
            actionButton("查看已挂载 U 盘") { showMountedStorageDialog() },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        diagRow.addView(
            View(this),
            LinearLayout.LayoutParams(dp(10), 1),
        )
        diagRow.addView(
            actionButton("连接自检") { showSelfCheck() },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        diagCard.addView(diagRow, marginTop(10))
        diagCard.addView(
            caption("点击“查看已挂载 U 盘”可核对当前识别到的 U 盘路径、状态与可用空间，支持浏览文件或导出到指定 U 盘。"),
            marginTop(6),
        )
        rightCol.addView(diagCard, marginTop(14))

        // ---- Card 5: 关于与开源 ----
        val aboutCard = cardContainer("关于与开源")
        infoRow(aboutCard, "应用", "CarPlayLegacy44", first = true)
        infoRow(aboutCard, "版本", versionName())
        infoRow(aboutCard, "包名", packageName)
        infoRow(aboutCard, "适用系统", "Android 4.3 / 4.4 及以上（API 18+）")
        infoRow(aboutCard, "开源致谢", "CarLink · DiPlay · xcertplay · JmDNS 等")
        infoRow(aboutCard, "开源协议", "GNU AGPL-3.0 / GPL-3.0 / Apache-2.0")
        aboutCard.addView(
            actionButton("开源许可证与法律声明") { LegacyOpenSourceLicenses.showDialog(this) },
            LinearLayout.LayoutParams(MATCH, dp(46)).apply { topMargin = dp(10) },
        )
        aboutCard.addView(
            caption(
                "本软件按开源许可证提供，不附带任何明示或暗示担保；源码见 github.com/git0x4c/CarPlayLegacy44。\n" +
                    "连接参数修改将在下次连接时生效，若正在投屏可点顶部“立即重连”。",
            ),
            marginTop(10),
        )
        rightCol.addView(aboutCard, marginTop(14))

        if (resources.configuration.screenWidthDp >= 820) {
            val columns = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            columns.addView(leftCol, LinearLayout.LayoutParams(0, WRAP, 1f))
            columns.addView(View(this), LinearLayout.LayoutParams(dp(16), 1))
            columns.addView(rightCol, LinearLayout.LayoutParams(0, WRAP, 1f))
            root.addView(columns, marginTop(16))
        } else {
            root.addView(leftCol, marginTop(14))
            root.addView(rightCol, marginTop(14))
        }

        refreshValues()
        return ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(LegacyUiTheme.BG)
            addView(root)
        }
    }

    private fun buildReconnectBanner(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = LegacyUiTheme.rounded(
                radiusPx = dp(14).toFloat(),
                fill = LegacyUiTheme.WARN_SOFT,
                stroke = LegacyUiTheme.WARN,
                strokeWidthPx = dp(1),
            )
        }
        bar.addView(
            text("部分设置需重连 CarPlay 后生效", 15, LegacyUiTheme.TEXT, bold = true),
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(12) },
        )
        val reconnectBtn = Button(this).apply {
            text = "立即重连"
            isAllCaps = false
            textSize = 14f
            typeface = LegacyUiTheme.typefaceMedium()
            setTextColor(LegacyUiTheme.TEXT_ON_ACCENT)
            setPadding(dp(16), 0, dp(16), 0)
            background = LegacyUiTheme.pressableRounded(
                radiusPx = dp(12).toFloat(),
                normalFill = LegacyUiTheme.WARN,
                pressedFill = LegacyUiTheme.BUSY,
            )
            setOnClickListener { reconnectNow() }
        }
        bar.addView(reconnectBtn, LinearLayout.LayoutParams(WRAP, dp(40)))
        return bar
    }

    private fun markReconnectNeeded() {
        if (refreshingValues) return
        CarPlayBackgroundSession.pruneIfClosed()
        if (CarPlayBackgroundSession.hasSession()) {
            reconnectNeeded = true
            reconnectBanner.visibility = View.VISIBLE
        }
    }

    private fun reconnectNow() {
        reconnectNeeded = false
        reconnectBanner.visibility = View.GONE
        CarPlayBackgroundSession.stop {
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val intent = Intent(this, CarPlayHostActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                AirPlayPersistence.saveWirelessEnabled(this, true)
                intent.putExtra(EXTRA_TRANSPORT_WIRELESS, true)
                startActivity(intent)
                finish()
            }
        }
    }

    private fun exportReport(target: DiagnosticStorageTargets.Target? = null) {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val fileName = "CarPlayLegacy44-report-$stamp.txt"
        val appContext = applicationContext
        Toast.makeText(this, "正在导出诊断报告…", Toast.LENGTH_SHORT).show()
        worker.execute {
            val outcome = runCatching { LegacyDiagnosticExport.export(appContext, fileName, preferredTarget = target) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val result = outcome.getOrNull()
                val title = if (result != null) "诊断报告已导出" else "导出失败"
                val message = if (result != null) {
                    formatExportSuccessMessage(result)
                } else {
                    outcome.exceptionOrNull()?.message ?: "未知错误"
                }
                AlertDialog.Builder(this)
                    .setTitle(title)
                    .setMessage(message)
                    .setNeutralButton("查看已挂载 U 盘") { _, _ -> showMountedStorageDialog() }
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }
    }

    private fun formatExportSuccessMessage(result: LegacyDiagnosticExport.Result): String {
        val heading = when (result.locationKind) {
            LegacyDiagnosticExport.LocationKind.EXTERNAL_USB ->
                "已写入外接 U 盘 / 存储（内容校验通过）"
            LegacyDiagnosticExport.LocationKind.PRIMARY_SHARED ->
                "已写入车机内部共享存储（未检测到可写 U 盘）"
            LegacyDiagnosticExport.LocationKind.APP_PRIVATE ->
                "已保存到应用私有目录（未找到可写外部存储）"
        }
        return buildString {
            appendLine(heading)
            appendLine("文件：${result.path}")
            append("大小：${formatByteSize(result.sizeBytes)}")
            if (result.failedAttempts.isNotEmpty()) {
                append("\n\n以下路径写入未成功（已自动尝试下一目标）：")
                for (attempt in result.failedAttempts) {
                    append("\n• ${attempt.path}（${attempt.error}）")
                }
            }
        }
    }

    private fun showMountedStorageDialog() {
        val appContext = applicationContext
        worker.execute {
            val targets = runCatching { DiagnosticStorageTargets.discover(appContext) }.getOrDefault(emptyList())
            val labels = targets.map { target -> formatStorageTargetLabel(target) }.toTypedArray()
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val builder = AlertDialog.Builder(this)
                    .setTitle("当前已挂载存储（${targets.size}）")
                    .setNeutralButton("刷新磁盘") { _, _ -> showMountedStorageDialog() }
                    .setNegativeButton("关闭", null)
                if (targets.isEmpty()) {
                    builder.setMessage("未发现已挂载的 U 盘或共享存储。请插入 U 盘并等待车机识别后点击“刷新磁盘”。")
                } else {
                    builder.setItems(labels) { _, index ->
                        showStorageTargetActions(targets[index])
                    }
                }
                builder.show()
            }
        }
    }

    private fun showStorageTargetActions(target: DiagnosticStorageTargets.Target) {
        val actions = arrayOf("导出诊断报告到此磁盘", "浏览此磁盘文件 / 预览日志")
        AlertDialog.Builder(this)
            .setTitle(target.directory.path)
            .setItems(actions) { _, which ->
                if (which == 0) {
                    if (target.readOnly) {
                        Toast.makeText(this, "该磁盘当前为只读状态，无法写入", Toast.LENGTH_SHORT).show()
                    } else {
                        exportReport(target = target)
                    }
                } else {
                    MountedStorageBrowser(this, target) { exportReport(target = target) }.show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun formatStorageTargetLabel(target: DiagnosticStorageTargets.Target): String {
        val kind = if (target.primary) "车机内部共享存储" else "外接 U 盘 / SD 卡"
        val writable = !target.readOnly && runCatching { target.directory.canWrite() }.getOrDefault(false)
        val status = when {
            target.readOnly -> "只读"
            writable -> "可写"
            target.isMediaRwInternal -> "系统挂载（可能受限）"
            else -> "权限待测"
        }
        val fs = target.fsType?.let { " · $it" }.orEmpty()
        val total = runCatching { target.directory.totalSpace }.getOrDefault(0L)
        val usable = runCatching { target.directory.usableSpace }.getOrDefault(0L)
        val space = if (total > 0L) " · 可用 ${formatByteSize(usable)} / ${formatByteSize(total)}" else ""
        return "$kind [$status$fs$space]\n${target.directory.path}"
    }

    private fun formatByteSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun showSelfCheck() {
        val appContext = applicationContext
        worker.execute {
            val report = AutoConnectSelfCheck.report(appContext) + "\n\n" +
                StartupDiagnosticSnapshot.report(appContext) + "\n\n" +
                AutoConnectDiagnostics.report(appContext)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val textView = text(report, 14, LegacyUiTheme.TEXT).apply {
                    setPadding(dp(20), dp(16), dp(20), dp(16))
                }
                AlertDialog.Builder(this).setTitle("连接自检")
                    .setView(ScrollView(this).apply { addView(textView) })
                    .setPositiveButton("关闭", null).show()
            }
        }
    }

    private fun refreshValues() {
        refreshingValues = true
        try {
            hotspotModeValue.text =
                if (AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.WIFI_P2P) {
                    "本地直连"
                } else {
                    "车机原厂热点"
                }
            scaleValue.text = scaleLabels[scales.indexOf(AirPlayPersistence.loadDisplayScaleTenths(this)).coerceAtLeast(0)]
            fpsValue.text = if (AirPlayPersistence.loadFps(this) == 60) "60 fps" else "30 fps"
            nightModeValue.text = AirPlayPersistence.loadNightModePolicy(this).labelZh
            bufferValue.text = AirPlayPersistence.loadMediaBufferMillis(this).toString() + " ms"
            silentConnectSwitch.isChecked = AirPlayPersistence.loadSilentBackgroundConnect(this)
            hevcSwitch.isChecked = AirPlayPersistence.loadHevcEnabled(this)
            quickAssistSwitch.isChecked = AirPlayPersistence.loadQuickAssistEnabled(this)
            defaultLogSwitch.isChecked = AirPlayPersistence.loadShowConnectionLogByDefault(this)
            carBluetoothAudioSwitch.isChecked = AirPlayPersistence.loadCarBluetoothAudio(this)
            geelyRoutingSwitch?.isChecked = AirPlayPersistence.loadGeelyAudioRouting(this)
            CarPlayBackgroundSession.pruneIfClosed()
            reconnectBanner.visibility =
                if (reconnectNeeded && CarPlayBackgroundSession.hasSession()) View.VISIBLE else View.GONE
        } finally {
            refreshingValues = false
        }
    }

    private fun versionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "unknown"
    }.getOrDefault("unknown")

    // ---- view helpers ---------------------------------------------------------------------

    private fun cardContainer(title: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = LegacyUiTheme.rounded(
            radiusPx = dp(18).toFloat(),
            fill = LegacyUiTheme.SURFACE,
            stroke = LegacyUiTheme.BORDER,
            strokeWidthPx = dp(1),
        )
        addView(text(title, 13, LegacyUiTheme.ACCENT, bold = true))
    }

    private fun valueRow(parent: LinearLayout, title: String, first: Boolean = false, click: () -> Unit): TextView {
        if (!first) parent.addView(LegacyUiTheme.divider(this))
        val line = clickableRow(click)
        line.addView(text(title, 16, LegacyUiTheme.TEXT), LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
        val value = text("", 14, LegacyUiTheme.ACCENT, bold = true)
        line.addView(value)
        line.addView(text("  ›", 16, LegacyUiTheme.DIM))
        parent.addView(line, if (first) marginTop(6) else LinearLayout.LayoutParams(MATCH, WRAP))
        return value
    }

    private fun infoRow(parent: LinearLayout, title: String, value: String, first: Boolean = false) {
        if (!first) parent.addView(LegacyUiTheme.divider(this))
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(10), dp(2), dp(10))
            minimumHeight = dp(42)
        }
        line.addView(text(title, 14, LegacyUiTheme.MUTED), LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
        line.addView(text(value, 14, LegacyUiTheme.TEXT))
        parent.addView(line, if (first) marginTop(6) else LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun toggleRow(
        parent: LinearLayout,
        title: String,
        first: Boolean = false,
        save: (Boolean) -> Unit,
    ): Switch {
        if (!first) parent.addView(LegacyUiTheme.divider(this))
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(10), dp(2), dp(10))
            minimumHeight = dp(52)
        }
        line.addView(text(title, 16, LegacyUiTheme.TEXT), LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(10) })
        val switch = Switch(this).apply {
            contentDescription = title
            setOnCheckedChangeListener { _, checked ->
                if (!refreshingValues) save(checked)
            }
        }
        line.setOnClickListener { switch.toggle() }
        line.addView(switch)
        parent.addView(line, if (first) marginTop(6) else LinearLayout.LayoutParams(MATCH, WRAP))
        return switch
    }

    private fun clickableRow(click: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), dp(11), dp(6), dp(11))
        minimumHeight = dp(52)
        background = LegacyUiTheme.pressableRounded(
            radiusPx = dp(10).toFloat(),
            normalFill = Color.TRANSPARENT,
            pressedFill = LegacyUiTheme.SURFACE_PRESSED,
        )
        setOnClickListener { click() }
    }

    private fun choose(title: String, options: List<String>, selected: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(options.toTypedArray(), selected) { dialog, which ->
                onPick(which)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun caption(value: String): TextView = text(value, 12, LegacyUiTheme.MUTED).apply {
        setPadding(dp(2), 0, dp(2), dp(8))
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = if (bold) LegacyUiTheme.typefaceMedium() else LegacyUiTheme.typefaceRegular()
        setLineSpacing(dp(3).toFloat(), 1f)
    }

    private fun headerButton(title: String, click: () -> Unit) = Button(this).apply {
        text = title
        isAllCaps = false
        textSize = 15f
        typeface = LegacyUiTheme.typefaceMedium()
        setTextColor(LegacyUiTheme.TEXT)
        background = LegacyUiTheme.pressableRounded(
            radiusPx = dp(14).toFloat(),
            normalFill = LegacyUiTheme.SURFACE,
            pressedFill = LegacyUiTheme.SURFACE_PRESSED,
            stroke = LegacyUiTheme.BORDER_STRONG,
            strokeWidthPx = dp(1),
        )
        setOnClickListener { click() }
    }

    private fun actionButton(title: String, click: () -> Unit) = Button(this).apply {
        text = title
        isAllCaps = false
        textSize = 15f
        typeface = LegacyUiTheme.typefaceMedium()
        setTextColor(LegacyUiTheme.TEXT)
        setPadding(dp(12), 0, dp(12), 0)
        background = LegacyUiTheme.pressableRounded(
            radiusPx = dp(13).toFloat(),
            normalFill = LegacyUiTheme.SURFACE_ALT,
            pressedFill = LegacyUiTheme.SURFACE_PRESSED,
            stroke = LegacyUiTheme.BORDER_STRONG,
            strokeWidthPx = dp(1),
        )
        setOnClickListener { click() }
    }

    private fun marginTop(value: Int) = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(value) }

    private fun dp(value: Int) = LegacyUiTheme.dp(this, value)

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
