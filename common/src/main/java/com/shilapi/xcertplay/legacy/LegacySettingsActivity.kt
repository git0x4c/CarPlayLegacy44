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
import com.shilapi.xcertplay.AudioChannelPreview
import com.shilapi.xcertplay.AutoConnectDiagnostics
import com.shilapi.xcertplay.AutoConnectSelfCheck
import com.shilapi.xcertplay.CarPlayBackgroundSession
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.DiagnosticStorageTargets
import com.shilapi.xcertplay.EXTRA_TRANSPORT_WIRELESS
import com.shilapi.xcertplay.MountedStorageBrowser
import com.shilapi.xcertplay.NightModePolicy
import com.shilapi.xcertplay.PhoneSyncedClock
import com.shilapi.xcertplay.StartupDiagnosticSnapshot
import com.shilapi.xcertplay.airplay.CarPlaySize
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
    private lateinit var transportValue: TextView
    private lateinit var hotspotModeValue: TextView
    private lateinit var p2pFallbackSwitch: Switch
    private lateinit var disableWifiBeforeApSwitch: Switch
    private lateinit var manualHotspotValue: TextView
    private lateinit var trustedPhonesValue: TextView
    private lateinit var silentConnectSwitch: Switch
    private lateinit var bootDelayValue: TextView

    private lateinit var scaleValue: TextView
    private lateinit var uiSizeValue: TextView
    private lateinit var fpsValue: TextView
    private lateinit var nightModeValue: TextView
    private lateinit var nightWindowValue: TextView
    private lateinit var safeAreaValue: TextView
    private lateinit var oemLabelValue: TextView
    private lateinit var rhdSwitch: Switch
    private lateinit var hevcSwitch: Switch
    private lateinit var quickAssistSwitch: Switch
    private lateinit var defaultLogSwitch: Switch

    private lateinit var carBluetoothAudioSwitch: Switch
    private lateinit var bufferValue: TextView
    private lateinit var steeringKeysValue: TextView
    private var geelyRoutingSwitch: Switch? = null

    private lateinit var offlineClockValue: TextView
    private lateinit var storageHealthCaption: TextView

    private var audioPreview: AudioChannelPreview? = null
    private var refreshingValues = false
    private var reconnectNeeded = false

    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "carplaylegacy44-settings").apply { isDaemon = true }
    }

    private val scales = listOf(10, 8, 6)
    private val scaleLabels = listOf("原始分辨率", "80%（更轻）", "60%（最轻）")
    private val bootDelays = listOf(0, 3, 5, 8)
    private val bootDelayLabels = listOf("不延迟（立即启动）", "延迟 3 秒", "延迟 5 秒（推荐慢开机车机）", "延迟 8 秒")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildContent())
    }

    override fun onResume() {
        super.onResume()
        refreshValues()
    }

    override fun onDestroy() {
        runCatching { audioPreview?.close() }
        audioPreview = null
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
        titleCol.addView(text("实时保存 · 离线车机友好 · 适配旧车机触控", 13, LegacyUiTheme.MUTED), marginTop(2))
        header.addView(titleCol, LinearLayout.LayoutParams(0, WRAP, 1f))
        header.addView(headerButton("返回") { finish() }, LinearLayout.LayoutParams(dp(100), dp(44)))
        root.addView(header)

        reconnectBanner = buildReconnectBanner()
        root.addView(reconnectBanner, marginTop(14))

        val leftCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val rightCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // ---- Card 1: 连接与自动化 ----
        val connectCard = cardContainer("连接与自动化")
        transportValue = valueRow(connectCard, "连接方式", first = true) {
            val current = if (AirPlayPersistence.loadWirelessEnabled(this)) 0 else 1
            choose("连接方式", listOf("无线 CarPlay（推荐）", "有线 USB CarPlay（实验性兜底）"), current) { index ->
                AirPlayPersistence.saveWirelessEnabled(this, index == 0)
                markReconnectNeeded()
                refreshValues()
            }
        }
        hotspotModeValue = valueRow(connectCard, "热点方式") {
            val modes = listOf(WirelessHotspotMode.MANUAL, WirelessHotspotMode.WIFI_P2P)
            val labels = listOf("车机原厂热点", "本地直连（不接管手机流量）")
            val current = modes.indexOf(AirPlayPersistence.loadWirelessHotspotMode(this)).coerceAtLeast(0)
            choose("热点方式", labels, current) { index ->
                AirPlayPersistence.saveWirelessHotspotMode(this, modes[index])
                if (modes[index] == WirelessHotspotMode.WIFI_P2P) {
                    AirPlayPersistence.saveP2pFirmwareUnsupported(this, false)
                }
                markReconnectNeeded()
                refreshValues()
            }
        }
        connectCard.addView(
            caption(
                "本地直连：用 Wi-Fi Direct 直连手机，手机继续使用 4G/5G 流量；老车机固件不支持建组时可自动回退到已保存的车机原厂热点。",
            ),
            marginTop(2),
        )
        p2pFallbackSwitch = toggleRow(connectCard, "本地直连失败时自动回退车机原厂热点") { checked ->
            AirPlayPersistence.saveHotspotP2pFallbackToManual(this, checked)
        }
        disableWifiBeforeApSwitch = toggleRow(connectCard, "自动开热点前先关闭 Wi-Fi（防单射频冲突）") { checked ->
            AirPlayPersistence.saveDisableWifiBeforeAp(this, checked)
        }
        manualHotspotValue = valueRow(connectCard, "手动填写 / 编辑车机热点") {
            LegacySettingsDialogs.showManualHotspotEditor(this) {
                markReconnectNeeded()
                refreshValues()
            }
        }
        valueRow(connectCard, "断网车机 · 手机保网向导（4G/5G 不掉线）") {
            StaticIpGuideCalculator.showDialog(this)
        }.text = "查看参数"
        trustedPhonesValue = valueRow(connectCard, "常用 iPhone 管理（多手机自动切换）") {
            LegacySettingsDialogs.showTrustedPhonesDialog(this) { refreshValues() }
        }
        silentConnectSwitch = toggleRow(connectCard, "静默后台连接（开机不弹首页）") { checked ->
            AirPlayPersistence.saveSilentBackgroundConnect(this, checked)
        }
        bootDelayValue = valueRow(connectCard, "开机自启延迟") {
            val current = bootDelays.indexOf(AirPlayPersistence.loadBootStartDelaySeconds(this)).coerceAtLeast(0)
            choose("开机自启延迟（适合慢开机 Android 4.4 车机）", bootDelayLabels, current) { idx ->
                AirPlayPersistence.saveBootStartDelaySeconds(this, bootDelays[idx])
                refreshValues()
            }
        }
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
        uiSizeValue = valueRow(displayCard, "CarPlay 图标大小") {
            val sizes = CarPlaySize.entries
            val labels = listOf("大图标（适合 7–8 寸屏）", "标准（推荐）", "小图标（一屏更多内容）")
            val current = sizes.indexOf(CarPlaySize.fromWidthMillimeters(AirPlayPersistence.loadWidthPhysicalMm(this))).coerceAtLeast(1)
            choose("CarPlay 图标大小", labels, current) { index ->
                AirPlayPersistence.saveWidthPhysicalMm(this, sizes[index].widthMillimeters)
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
            val labels = policies.map { it.displayLabelZh(this) }
            val current = policies.indexOf(AirPlayPersistence.loadNightModePolicy(this)).coerceAtLeast(0)
            choose("日夜模式", labels, current) { index ->
                AirPlayPersistence.saveNightModePolicy(this, policies[index])
                refreshValues()
            }
        }
        nightWindowValue = valueRow(displayCard, "自动夜间模式时段") {
            LegacySettingsDialogs.showNightWindowDialog(this) { refreshValues() }
        }
        safeAreaValue = valueRow(displayCard, "安全区边距（避让原厂顶/底/侧栏）") {
            LegacySettingsDialogs.showSafeAreaDialog(this) {
                markReconnectNeeded()
                refreshValues()
            }
        }
        oemLabelValue = valueRow(displayCard, "返回原车图标名称") {
            LegacySettingsDialogs.showOemLabelDialog(this) {
                markReconnectNeeded()
                refreshValues()
            }
        }
        rhdSwitch = toggleRow(displayCard, "右舵模式（右侧驾驶位布局）") { checked ->
            AirPlayPersistence.saveRightHandDrive(this, checked)
            markReconnectNeeded()
        }
        hevcSwitch = toggleRow(displayCard, "HEVC 视频（更省带宽，老车机不一定支持）") { checked ->
            AirPlayPersistence.saveHevcEnabled(this, checked)
            markReconnectNeeded()
        }
        quickAssistSwitch = toggleRow(displayCard, "投屏边缘快捷浮球（首页 / Siri / 日夜 / 重连 / 日志）") { checked ->
            AirPlayPersistence.saveQuickAssistEnabled(this, checked)
        }
        defaultLogSwitch = toggleRow(displayCard, "连接页默认展开诊断日志") { checked ->
            AirPlayPersistence.saveShowConnectionLogByDefault(this, checked)
        }
        leftCol.addView(displayCard, marginTop(14))

        // ---- Card 3: 音频、蓝牙与方向盘按键 ----
        val audioCard = cardContainer("音频、蓝牙与方向盘按键")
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
        valueRow(audioCard, "音频通道一键试音") { showAudioPreviewDialog() }.text = "播放测试音"
        steeringKeysValue = valueRow(audioCard, "方向盘按键学习（Siri / 切歌 / 暂停）") {
            SteeringKeyMap.showLearnDialog(this) { refreshValues() }
        }
        if (GeelyAudioCapabilities.detect() != null) {
            geelyRoutingSwitch = toggleRow(audioCard, "吉利原厂音频通道（热点语音/音乐分离）") { checked ->
                AirPlayPersistence.saveGeelyAudioRouting(this, checked)
                markReconnectNeeded()
            }
        }
        rightCol.addView(audioCard)

        // ---- Card 4: 离线时钟、诊断与免 U 盘工具 ----
        val diagCard = cardContainer("离线时钟、诊断与免 U 盘工具")
        offlineClockValue = valueRow(diagCard, "离线时钟校准（iAP2 / 手机同步）", first = true) {
            showOfflineClockDialog()
        }
        diagCard.addView(
            accentButton("启动手机扫码助手（免 U 盘取日志 / 推 APK 升级 / 校时）") {
                LanCompanionDialog.show(this) { refreshValues() }
            },
            LinearLayout.LayoutParams(MATCH, dp(50)).apply { topMargin = dp(10) },
        )
        diagCard.addView(
            actionButton("一键导出诊断报告（优先写到 U 盘）") { exportReport() },
            LinearLayout.LayoutParams(MATCH, dp(48)).apply { topMargin = dp(10) },
        )
        val diagRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        diagRow1.addView(
            actionButton("查看已挂载 U 盘") { showMountedStorageDialog() },
            LinearLayout.LayoutParams(0, dp(46), 1f),
        )
        diagRow1.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        diagRow1.addView(
            actionButton("连接自检") { showSelfCheck() },
            LinearLayout.LayoutParams(0, dp(46), 1f),
        )
        diagRow1.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        diagRow1.addView(
            actionButton("性能体检") { showPerfSummary() },
            LinearLayout.LayoutParams(0, dp(46), 1f),
        )
        diagCard.addView(diagRow1, marginTop(10))

        val diagRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        diagRow2.addView(
            actionButton("配置备份/恢复") {
                LegacySettingsDialogs.showConfigBackupRestoreMenu(this, worker) {
                    markReconnectNeeded()
                    refreshValues()
                }
            },
            LinearLayout.LayoutParams(0, dp(46), 1f),
        )
        diagRow2.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        diagRow2.addView(
            actionButton("备份 APK 到 U 盘") { LegacySettingsDialogs.backupCurrentApkToUsb(this, worker) },
            LinearLayout.LayoutParams(0, dp(46), 1f),
        )
        diagRow2.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        diagRow2.addView(
            actionButton("清理缓存") { confirmClearCache() },
            LinearLayout.LayoutParams(0, dp(46), 1f),
        )
        diagCard.addView(diagRow2, marginTop(10))

        diagCard.addView(
            actionButton("离线帮助与排障手册（无需联网）") { LegacyOfflineHelp.showDialog(this) },
            LinearLayout.LayoutParams(MATCH, dp(46)).apply { topMargin = dp(10) },
        )
        storageHealthCaption = caption("点击“查看已挂载 U 盘”可核对当前识别到的 U 盘路径、状态与可用空间。")
        diagCard.addView(storageHealthCaption, marginTop(6))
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

    private fun showAudioPreviewDialog() {
        val options = arrayOf(
            "试播媒体通道提示音（默认媒体流）",
            "试播导航播报通道提示音",
        )
        AlertDialog.Builder(this)
            .setTitle("音频通道一键试音")
            .setItems(options) { _, which ->
                val preview = audioPreview ?: AudioChannelPreview(applicationContext) { ch ->
                    Toast.makeText(this, "通道 $ch 无法初始化音频输出", Toast.LENGTH_SHORT).show()
                }.also { audioPreview = it }
                if (which == 0) {
                    preview.play(AirPlayPersistence.loadMediaAudioChannel(this), navigation = false)
                    Toast.makeText(this, "正在播放媒体通道测试音…", Toast.LENGTH_SHORT).show()
                } else {
                    preview.play(AirPlayPersistence.loadNavigationAudioChannel(this), navigation = true)
                    Toast.makeText(this, "正在播放导航通道测试音…", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showOfflineClockDialog() {
        val summary = PhoneSyncedClock.diagnosticSummary(this)
        val snap = PhoneSyncedClock.snapshot(this)
        val statusText = when {
            snap.calibrated -> "已通过 ${snap.source} 校准时间：${snap.formatLocal("yyyy-MM-dd HH:mm:ss")}\n" +
                "定时日夜模式与诊断报告文件名已自动使用校准时间（无需 Root）。"
            snap.systemClockSuspect -> "检测到断网车机系统时钟疑似复位/异常！\n" +
                "连接一次 CarPlay 或点击下方“手机扫码助手”访问一次，App 即会自动校准时间。"
            else -> "当前使用车机系统时间：${snap.formatLocal("yyyy-MM-dd HH:mm:ss")}。\n" +
                "连接 CarPlay 后会自动与 iPhone 对时以防断网漂移。"
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("断网离线时钟校准")
            .setMessage("$statusText\n\n详细状态：\n$summary")
            .setNegativeButton("关闭", null)
        if (snap.calibrated) {
            builder.setPositiveButton("尝试同步到系统时间（需系统权限/Root）") { _, _ ->
                worker.execute {
                    val res = PhoneSyncedClock.trySyncSystemClock(applicationContext, allowRootFallback = true)
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        AlertDialog.Builder(this)
                            .setTitle(if (res.success) "系统时间同步成功" else "系统时间未修改")
                            .setMessage(res.message)
                            .setPositiveButton("知道了", null)
                            .show()
                        refreshValues()
                    }
                }
            }
        }
        builder.show()
    }

    private fun showPerfSummary() {
        val appContext = applicationContext
        worker.execute {
            val report = LegacyPerfSummary.buildReport(appContext)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val tv = text(report, 14, LegacyUiTheme.TEXT).apply {
                    setPadding(dp(20), dp(16), dp(20), dp(16))
                }
                AlertDialog.Builder(this)
                    .setTitle("车机性能体检摘要")
                    .setView(ScrollView(this).apply { addView(tv) })
                    .setPositiveButton("关闭", null)
                    .show()
            }
        }
    }

    private fun confirmClearCache() {
        val health = OfflineConfigBackup.inspectStorageHealth(this)
        val totalKb = (health.logBytes + health.apkCacheBytes) / 1024L
        AlertDialog.Builder(this)
            .setTitle("清理日志与安装包缓存")
            .setMessage(
                "当前占用约 $totalKb KB（历史日志 ${health.logFileCount} 个，暂存 APK ${health.apkCacheCount} 个）。\n" +
                    "清理不会影响已保存的热点、蓝牙和任何设置。",
            )
            .setPositiveButton("立即清理") { _, _ ->
                worker.execute {
                    val freed = OfflineConfigBackup.clearLogsAndApkCache(applicationContext)
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        Toast.makeText(this, "已释放 ${formatByteSize(freed)}", Toast.LENGTH_SHORT).show()
                        refreshValues()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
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
                intent.putExtra(EXTRA_TRANSPORT_WIRELESS, AirPlayPersistence.loadWirelessEnabled(this))
                startActivity(intent)
                finish()
            }
        }
    }

    private fun exportReport(target: DiagnosticStorageTargets.Target? = null) {
        val stamp = PhoneSyncedClock.formatLocal(this, "yyyyMMdd-HHmmss")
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
                PhoneSyncedClock.diagnosticSummary(appContext) + "\n\n" +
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
            transportValue.text = if (AirPlayPersistence.loadWirelessEnabled(this)) "无线 CarPlay" else "有线 USB"
            hotspotModeValue.text =
                if (AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.WIFI_P2P) {
                    "本地直连"
                } else {
                    "车机原厂热点"
                }
            p2pFallbackSwitch.isChecked = AirPlayPersistence.loadHotspotP2pFallbackToManual(this)
            disableWifiBeforeApSwitch.isChecked = AirPlayPersistence.loadDisableWifiBeforeAp(this)
            val ssid = AirPlayPersistence.loadManualHotspotSsid(this)
            manualHotspotValue.text = if (ssid.isBlank()) "未填写" else ssid
            val trustedCount = DiPlayPreferences.trustedPhones(this).size
            trustedPhonesValue.text = if (trustedCount == 0) "未添加" else "$trustedCount 台"
            silentConnectSwitch.isChecked = AirPlayPersistence.loadSilentBackgroundConnect(this)
            val delaySec = AirPlayPersistence.loadBootStartDelaySeconds(this)
            bootDelayValue.text = if (delaySec == 0) "不延迟" else "${delaySec} 秒"

            scaleValue.text = scaleLabels[scales.indexOf(AirPlayPersistence.loadDisplayScaleTenths(this)).coerceAtLeast(0)]
            uiSizeValue.text = when (CarPlaySize.fromWidthMillimeters(AirPlayPersistence.loadWidthPhysicalMm(this))) {
                CarPlaySize.LARGE -> "大图标"
                CarPlaySize.MEDIUM -> "标准"
                CarPlaySize.SMALL -> "小图标"
            }
            fpsValue.text = if (AirPlayPersistence.loadFps(this) == 60) "60 fps" else "30 fps"
            nightModeValue.text = AirPlayPersistence.loadNightModePolicy(this).displayLabelZh(this)
            nightWindowValue.text =
                "${NightModePolicy.formatMinuteOfDay(AirPlayPersistence.loadNightModeStartMinute(this))}–" +
                NightModePolicy.formatMinuteOfDay(AirPlayPersistence.loadNightModeEndMinute(this))

            val dm = resources.displayMetrics
            val (savedW, savedH) = AirPlayPersistence.loadMaximumDetectedDisplay(this)
            val refW = if (savedW > 0 && savedH > 0) savedW else dm.widthPixels.coerceAtLeast(800)
            val refH = if (savedW > 0 && savedH > 0) savedH else dm.heightPixels.coerceAtLeast(480)
            safeAreaValue.text = if (AirPlayPersistence.loadSafeAreaRect(this, refW, refH) != null) "已自定义" else "全屏默认"
            oemLabelValue.text = AirPlayPersistence.loadOemLabel(this)
            rhdSwitch.isChecked = AirPlayPersistence.loadRightHandDrive(this)
            hevcSwitch.isChecked = AirPlayPersistence.loadHevcEnabled(this)
            quickAssistSwitch.isChecked = AirPlayPersistence.loadQuickAssistEnabled(this)
            defaultLogSwitch.isChecked = AirPlayPersistence.loadShowConnectionLogByDefault(this)

            carBluetoothAudioSwitch.isChecked = AirPlayPersistence.loadCarBluetoothAudio(this)
            bufferValue.text = AirPlayPersistence.loadMediaBufferMillis(this).toString() + " ms"
            val keyBindings = SteeringKeyMap.allBindings(this).size
            steeringKeysValue.text = if (keyBindings == 0) "默认" else "已学习 $keyBindings 键"
            geelyRoutingSwitch?.isChecked = AirPlayPersistence.loadGeelyAudioRouting(this)

            val clockSnap = PhoneSyncedClock.snapshot(this)
            offlineClockValue.text = when {
                clockSnap.calibrated -> "已校准 · ${clockSnap.formatLocal("HH:mm")}"
                clockSnap.systemClockSuspect -> "时钟异常 · 待校准"
                else -> "系统 · ${clockSnap.formatLocal("HH:mm")}"
            }
            val storage = OfflineConfigBackup.inspectStorageHealth(this)
            val lowWarn = if (storage.lowStorage) "（⚠ 内部剩余空间不足 32 MB，建议清理）" else ""
            storageHealthCaption.text =
                "日志 ${formatByteSize(storage.logBytes)} · 安装包缓存 ${formatByteSize(storage.apkCacheBytes)} · 可用 ${formatByteSize(storage.internalFreeBytes)}$lowWarn"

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

    private fun accentButton(title: String, click: () -> Unit) = Button(this).apply {
        text = title
        isAllCaps = false
        textSize = 15f
        typeface = LegacyUiTheme.typefaceMedium()
        setTextColor(LegacyUiTheme.TEXT_ON_ACCENT)
        setPadding(dp(12), 0, dp(12), 0)
        background = LegacyUiTheme.pressableRounded(
            radiusPx = dp(13).toFloat(),
            normalFill = LegacyUiTheme.ACCENT,
            pressedFill = LegacyUiTheme.ACCENT_PRESSED,
        )
        setOnClickListener { click() }
    }

    private fun actionButton(title: String, click: () -> Unit) = Button(this).apply {
        text = title
        isAllCaps = false
        textSize = 14f
        typeface = LegacyUiTheme.typefaceMedium()
        setTextColor(LegacyUiTheme.TEXT)
        setPadding(dp(10), 0, dp(10), 0)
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
