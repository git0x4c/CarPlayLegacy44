package com.shilapi.xcertplay.legacy

import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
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
import com.shilapi.xcertplay.AutoConnectAction
import com.shilapi.xcertplay.AutoConnectDiagnostics
import com.shilapi.xcertplay.AutoConnectPolicy
import com.shilapi.xcertplay.AutoConnectSelfCheck
import com.shilapi.xcertplay.AutoConnectTriggerState
import com.shilapi.xcertplay.CarPlayBackgroundSession
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.DiPlayBootstrap
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.EXTRA_TRANSPORT_WIRELESS
import com.shilapi.xcertplay.NightModePolicy
import com.shilapi.xcertplay.PhoneSyncedClock
import com.shilapi.xcertplay.StartupDiagnosticSnapshot
import com.shilapi.xcertplay.compat.systemService
import com.shilapi.xcertplay.network.CarHotspotReadResult
import com.shilapi.xcertplay.network.CarHotspotStartResult
import com.shilapi.xcertplay.network.CarHotspotState
import com.shilapi.xcertplay.network.CarHotspotStatus
import com.shilapi.xcertplay.network.CarHotspotTools
import com.shilapi.xcertplay.orchestration.ManualHotspotValidation
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CarPlayLegacy44 landscape-first cockpit home screen for Android 4.3 / 4.4+ head units.
 *
 * Built entirely with native Android Views (no Compose / Material) so it renders crisply and
 * reliably on Dalvik / API 18-19. The projection surface remains [CarPlayHostActivity].
 */
class LegacyHomeActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var statusDotView: View
    private lateinit var heroTitleView: TextView
    private lateinit var readinessView: TextView
    private lateinit var clockBadgeView: TextView
    private lateinit var btChipView: TextView
    private lateinit var hotspotChipView: TextView
    private lateinit var phoneChipView: TextView
    private lateinit var audioChipView: TextView
    private lateinit var connectButton: Button
    private lateinit var disconnectButton: Button
    private lateinit var phoneButtonView: Button
    private lateinit var setupBadgeView: TextView
    private var hotspotRow: View? = null

    private lateinit var autoConnectSwitch: Switch
    private lateinit var autoHotspotSwitch: Switch
    private lateinit var bootSwitch: Switch
    private lateinit var silentSwitch: Switch
    private lateinit var carBtAudioSwitch: Switch
    private lateinit var nightModeValueView: TextView
    private lateinit var hotspotModeValueView: TextView

    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "carplaylegacy44-home").apply { isDaemon = true }
    }
    private val busy = AtomicBoolean(false)
    private var attempts = 0
    private var lastAttemptAt = 0L
    private var observedBtWakeGen = AutoConnectTriggerState.btWakeGeneration.get()
    private var autoSetupAttempted = false
    private var autoHotspotStartAttempted = false
    private var autoConnectSteps = 0
    private var authReady = true
    private var guideShown = false
    private var updatingSwitches = false
    private var lastRenderedState: HomeRenderState? = null

    private val uiScale: Float by lazy {
        when {
            resources.configuration.screenWidthDp >= 1200 -> 1.15f
            resources.configuration.screenWidthDp >= 900 -> 1.05f
            else -> 0.96f
        }
    }
    private val isWideLandscape: Boolean
        get() = resources.configuration.screenWidthDp >= 700

    @Volatile private var snapshot: StatusSnapshot? = null
    private var statusPolling = false
    private val statusPoll = object : Runnable {
        override fun run() {
            if (isFinishing || !statusPolling) return
            val context = applicationContext
            worker.execute {
                val next = readSnapshot(context)
                snapshot = next
                handler.post { if (!isFinishing) applySnapshot(next) }
            }
            handler.postDelayed(this, STATUS_POLL_MILLIS)
        }
    }

    private data class StatusSnapshot(
        val bluetoothOn: Boolean,
        val iPhones: Int,
        val hotspot: Boolean?,
        val phoneBtConnected: Boolean?,
        val readiness: AutoConnectSelfCheck.Readiness,
    )

    private data class HomeRenderState(
        val sessionRunning: Boolean,
        val authReady: Boolean,
        val manualPaused: Boolean,
        val bluetoothOn: Boolean?,
        val iPhones: Int?,
        val hotspotOn: Boolean?,
        val readiness: AutoConnectSelfCheck.Readiness?,
        val hotspotMode: WirelessHotspotMode,
        val profileSaved: Boolean,
        val phoneAddress: String?,
        val phoneName: String,
        val autoConnect: Boolean,
        val autoStartHotspot: Boolean,
        val autoStartOnBoot: Boolean,
        val silentBackground: Boolean,
        val carBluetoothAudio: Boolean,
        val nightModePolicy: NightModePolicy,
        val wirelessEnabled: Boolean,
        val trustedCount: Int,
        val clockBadgeText: String,
        val clockSuspect: Boolean,
    )

    private val tick = object : Runnable {
        override fun run() {
            refreshStatus()
            maybeAutoConnect()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authReady = true
        setContentView(buildContent())
        val appContext = applicationContext
        if (!DiPlayBootstrap.isReady()) {
            worker.execute {
                val ok = runCatching { DiPlayBootstrap.ensure(appContext) }.isSuccess
                handler.post {
                    if (isFinishing) return@post
                    authReady = ok
                    if (!ok) toast("认证信息加载失败，无法连接 CarPlay")
                    refreshStatus(force = true)
                }
            }
        }
        if (!autoSetupAttempted) {
            autoSetupAttempted = true
            worker.execute {
                val selectedPhone = LegacyAutoSetup.tryAutoSelectSingleIphone(appContext)
                val switchedTrusted = LegacyAutoSetup.trySwitchToConnectedTrustedIphone(appContext)
                val hotspotSaved = LegacyAutoSetup.tryAutoReadHotspotProfile(appContext)
                if (selectedPhone != null || switchedTrusted != null || hotspotSaved) {
                    handler.post {
                        if (isFinishing) return@post
                        if (selectedPhone != null) {
                            toast("已自动选中已配对的 iPhone：$selectedPhone")
                        } else if (switchedTrusted != null) {
                            toast("已自动切换到当前在线的 iPhone：$switchedTrusted")
                        }
                        if (hotspotSaved) {
                            toast("已自动读取并保存车机热点信息")
                        }
                        refreshStatus(force = true)
                    }
                }
            }
        }
        statusPolling = true
        handler.post(statusPoll)
    }

    override fun onResume() {
        super.onResume()
        AutoConnectTriggerState.legacyHomeVisible = true
        refreshStatus(force = true)
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
        if (!statusPolling) {
            statusPolling = true
            handler.post(statusPoll)
        }
        maybeAutoConnect()
        showFirstRunGuide()
    }

    private fun showFirstRunGuide() {
        if (guideShown) return
        guideShown = true
        val needsPhone = DiPlayPreferences.phoneAddress(this) == null
        val needsProfile = AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
            AirPlayPersistence.loadManualHotspotSsid(this).isBlank()
        if (!needsPhone && !needsProfile) return
        AlertDialog.Builder(this)
            .setTitle("首次使用，三步设置")
            .setMessage(
                "1. 在 iPhone 上打开蓝牙，与本车机配对；\n" +
                    "2. 点“选择 iPhone”，选中已配对的那台（若只配对了一台会自动选中）；\n" +
                    "3. 用“打开车机热点”打开热点后点“读取车机热点”保存；或在右侧“热点方式”切为“本地直连”。\n\n" +
                    "之后点“连接 CarPlay”；想上车无感自动连，点右侧“一键全开”即可。",
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    override fun onPause() {
        AutoConnectTriggerState.legacyHomeVisible = false
        handler.removeCallbacks(tick)
        statusPolling = false
        handler.removeCallbacks(statusPoll)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(autoConnectStep)
        handler.removeCallbacks(statusPoll)
        worker.shutdownNow()
        super.onDestroy()
    }

    // ---- UI -------------------------------------------------------------------------------

    private fun buildContent(): View {
        val horizontalPad = dp(if (resources.configuration.screenWidthDp >= 900) 28 else 18)
        val verticalPad = dp(if (resources.configuration.screenWidthDp >= 900) 20 else 14)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(horizontalPad, verticalPad, horizontalPad, verticalPad)
            setBackgroundColor(LegacyUiTheme.BG)
        }

        root.addView(buildHeader())

        val leftCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val rightCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        leftCol.addView(buildHeroCard())
        leftCol.addView(buildPrimaryActionRow(), marginTop(14))
        leftCol.addView(buildSetupCard(), marginTop(14))

        rightCol.addView(buildAutomationCard())
        rightCol.addView(buildQuickControlsCard(), marginTop(14))

        if (isWideLandscape) {
            val columns = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            columns.addView(leftCol, LinearLayout.LayoutParams(0, WRAP, 1.15f))
            columns.addView(space(dp(16)), LinearLayout.LayoutParams(dp(16), 1))
            columns.addView(rightCol, LinearLayout.LayoutParams(0, WRAP, 0.85f))
            root.addView(columns, marginTop(16))
        } else {
            root.addView(leftCol, marginTop(14))
            root.addView(rightCol, marginTop(14))
        }

        refreshStatus(force = true)
        return ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(LegacyUiTheme.BG)
            addView(root)
        }
    }

    private fun buildHeader(): View {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleGroup = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandDot = View(this).apply {
            background = LegacyUiTheme.dot(LegacyUiTheme.ACCENT)
        }
        titleRow.addView(brandDot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) })
        titleRow.addView(text("CarPlayLegacy44", 24, LegacyUiTheme.TEXT, bold = true))
        val versionPill = TextView(this).apply {
            text = "v" + versionName()
            textSize = 11f * uiScale
            setTextColor(LegacyUiTheme.ACCENT)
            typeface = LegacyUiTheme.typefaceMedium()
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = LegacyUiTheme.rounded(dp(10).toFloat(), LegacyUiTheme.ACCENT_SOFT)
        }
        titleRow.addView(
            versionPill,
            LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(10) },
        )
        titleGroup.addView(titleRow)
        titleGroup.addView(
            text("Android 4.4+ 车机无线 CarPlay", 13, LegacyUiTheme.MUTED),
            LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(2) },
        )

        header.addView(titleGroup, LinearLayout.LayoutParams(0, WRAP, 1f))

        clockBadgeView = TextView(this).apply {
            text = ""
            textSize = 12f * uiScale
            typeface = LegacyUiTheme.typefaceMedium()
            setTextColor(LegacyUiTheme.MUTED)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = LegacyUiTheme.rounded(dp(10).toFloat(), LegacyUiTheme.SURFACE_ALT, LegacyUiTheme.BORDER, dp(1))
            visibility = View.GONE
        }
        header.addView(clockBadgeView, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(10) })

        val helpBtn = headerPillButton("离线帮助") { LegacyOfflineHelp.showDialog(this) }
        val diagBtn = headerPillButton("连接自检") { showDiagnostics() }
        val settingsBtn = headerPillButton("设置") {
            startActivity(Intent(this, LegacySettingsActivity::class.java))
        }
        header.addView(helpBtn, LinearLayout.LayoutParams(WRAP, dp(42)).apply { rightMargin = dp(8) })
        header.addView(diagBtn, LinearLayout.LayoutParams(WRAP, dp(42)).apply { rightMargin = dp(8) })
        header.addView(settingsBtn, LinearLayout.LayoutParams(WRAP, dp(42)))
        return header
    }

    private fun buildHeroCard(): View {
        val card = cardContainer()

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDotView = View(this).apply {
            background = LegacyUiTheme.dot(LegacyUiTheme.BUSY)
        }
        topRow.addView(statusDotView, LinearLayout.LayoutParams(dp(11), dp(11)).apply { rightMargin = dp(10) })
        heroTitleView = text("正在读取车机状态…", 19, LegacyUiTheme.TEXT, bold = true)
        topRow.addView(heroTitleView, LinearLayout.LayoutParams(0, WRAP, 1f))
        card.addView(topRow)

        readinessView = text("自检：正在读取状态…", 14, LegacyUiTheme.MUTED)
        card.addView(readinessView, marginTop(6))

        val chipRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btChipView = statusChip("蓝牙 · 读取中")
        hotspotChipView = statusChip("热点 · 读取中")
        chipRow1.addView(btChipView, LinearLayout.LayoutParams(0, WRAP, 1f))
        chipRow1.addView(space(dp(8)), LinearLayout.LayoutParams(dp(8), 1))
        chipRow1.addView(hotspotChipView, LinearLayout.LayoutParams(0, WRAP, 1f))
        card.addView(chipRow1, marginTop(12))

        val chipRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        phoneChipView = statusChip("手机 · 未选择")
        audioChipView = statusChip("音频 · CarPlay")
        chipRow2.addView(phoneChipView, LinearLayout.LayoutParams(0, WRAP, 1f))
        chipRow2.addView(space(dp(8)), LinearLayout.LayoutParams(dp(8), 1))
        chipRow2.addView(audioChipView, LinearLayout.LayoutParams(0, WRAP, 1f))
        card.addView(chipRow2, marginTop(8))

        return card
    }

    private fun buildPrimaryActionRow(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        connectButton = primaryButton("连接 CarPlay") { connect() }
        disconnectButton = dangerButton("断开") { disconnect() }
        row.addView(connectButton, LinearLayout.LayoutParams(0, dp(58), 1.45f))
        row.addView(space(dp(12)), LinearLayout.LayoutParams(dp(12), 1))
        row.addView(disconnectButton, LinearLayout.LayoutParams(0, dp(58), 0.75f))
        return row
    }

    private fun buildSetupCard(): View {
        val card = cardContainer()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(sectionTitle("设备与热点"), LinearLayout.LayoutParams(0, WRAP, 1f))
        setupBadgeView = TextView(this).apply {
            text = "已就绪"
            textSize = 12f * uiScale
            typeface = LegacyUiTheme.typefaceMedium()
            setTextColor(LegacyUiTheme.OK)
            setPadding(dp(9), dp(3), dp(9), dp(3))
            background = LegacyUiTheme.rounded(dp(10).toFloat(), LegacyUiTheme.OK_SOFT)
        }
        header.addView(setupBadgeView)
        card.addView(header)

        phoneButtonView = secondaryButton(phoneLabel()) { choosePhone() }
        card.addView(phoneButtonView, LinearLayout.LayoutParams(MATCH, dp(48)).apply { topMargin = dp(10) })

        val hRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hRow.addView(secondaryButton("读取车机热点") { readHotspot() }, LinearLayout.LayoutParams(0, dp(48), 1f))
        hRow.addView(space(dp(10)), LinearLayout.LayoutParams(dp(10), 1))
        hRow.addView(secondaryButton("打开车机热点") { startHotspot() }, LinearLayout.LayoutParams(0, dp(48), 1f))
        hotspotRow = hRow
        card.addView(hRow, marginTop(10))

        return card
    }

    private fun buildAutomationCard(): View {
        val card = cardContainer()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(sectionTitle("自动连接"), LinearLayout.LayoutParams(0, WRAP, 1f))
        val enableAllBtn = Button(this).apply {
            text = "一键全开"
            isAllCaps = false
            textSize = 13f * uiScale
            typeface = LegacyUiTheme.typefaceMedium()
            setTextColor(LegacyUiTheme.ACCENT)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            minHeight = dp(34)
            minimumHeight = dp(34)
            background = LegacyUiTheme.pressableRounded(
                radiusPx = dp(12).toFloat(),
                normalFill = LegacyUiTheme.ACCENT_SOFT,
                pressedFill = LegacyUiTheme.SURFACE_PRESSED,
                stroke = LegacyUiTheme.ACCENT,
                strokeWidthPx = dp(1),
            )
            setOnClickListener { enableFullAutomation() }
        }
        header.addView(enableAllBtn, LinearLayout.LayoutParams(WRAP, dp(34)))
        card.addView(header)

        autoConnectSwitch = addToggleRow(card, "打开 CarPlayLegacy44 时连接", first = true) { checked ->
            DiPlayPreferences.saveAutoConnect(this, checked)
            refreshStatus(force = true)
        }
        autoHotspotSwitch = addToggleRow(card, "自动开启车机热点") { checked ->
            DiPlayPreferences.saveAutoStartHotspot(this, checked)
            refreshStatus(force = true)
        }
        bootSwitch = addToggleRow(card, "车机启动后打开") { checked ->
            AirPlayPersistence.saveAutoStartOnBoot(this, checked)
            refreshStatus(force = true)
        }
        silentSwitch = addToggleRow(card, "静默后台连接（开机不弹首页，连通切全屏）") { checked ->
            AirPlayPersistence.saveSilentBackgroundConnect(this, checked)
            refreshStatus(force = true)
        }
        return card
    }

    private fun buildQuickControlsCard(): View {
        val card = cardContainer()
        card.addView(sectionTitle("驾车快捷控制"))

        carBtAudioSwitch = addToggleRow(card, "声音走车机蓝牙", first = true) { checked ->
            AirPlayPersistence.saveCarBluetoothAudio(this, checked)
            refreshStatus(force = true)
        }

        card.addView(LegacyUiTheme.divider(this))
        nightModeValueView = addValueRow(card, "日夜模式") { cycleNightModePolicy() }

        card.addView(LegacyUiTheme.divider(this))
        hotspotModeValueView = addValueRow(card, "热点方式") { chooseHotspotMode() }

        return card
    }

    private fun enableFullAutomation() {
        DiPlayPreferences.saveAutoConnect(this, true)
        DiPlayPreferences.saveAutoStartHotspot(this, true)
        AirPlayPersistence.saveAutoStartOnBoot(this, true)
        AirPlayPersistence.saveSilentBackgroundConnect(this, false)
        DiPlayPreferences.clearManualDisconnectPause(this)
        refreshStatus(force = true)
        toast("已开启自动连接、自动热点与开机自启")
        maybeAutoConnect()
    }

    private fun cycleNightModePolicy() {
        val policies = NightModePolicy.values()
        val current = AirPlayPersistence.loadNightModePolicy(this)
        val next = policies[(policies.indexOf(current) + 1) % policies.size]
        AirPlayPersistence.saveNightModePolicy(this, next)
        refreshStatus(force = true)
        toast("日夜模式：${next.labelZh}")
    }

    private fun chooseHotspotMode() {
        val modes = listOf(WirelessHotspotMode.MANUAL, WirelessHotspotMode.WIFI_P2P)
        val labels = arrayOf("车机原厂热点", "本地直连（不接管手机流量）")
        val current = modes.indexOf(AirPlayPersistence.loadWirelessHotspotMode(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("热点方式")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                AirPlayPersistence.saveWirelessHotspotMode(this, modes[which])
                refreshStatus(force = true)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---- live status (diff-guarded) -------------------------------------------------------

    private fun refreshStatus(force: Boolean = false) {
        CarPlayBackgroundSession.pruneIfClosed()
        val session = CarPlayBackgroundSession.hasSession()
        val current = snapshot
        val mode = AirPlayPersistence.loadWirelessHotspotMode(this)
        val profileSaved = mode != WirelessHotspotMode.MANUAL ||
            ManualHotspotValidation.error(
                AirPlayPersistence.loadManualHotspotSsid(this),
                AirPlayPersistence.loadManualHotspotPassphrase(this),
            ) == null
        val phoneAddress = DiPlayPreferences.phoneAddress(this)
        val phoneName = DiPlayPreferences.phoneName(this)
        val manualPaused = DiPlayPreferences.isManualDisconnectPaused(this)
        val clockSnap = PhoneSyncedClock.snapshot(this)
        val clockBadge = when {
            clockSnap.calibrated -> "已校时 · ${clockSnap.formatLocal("HH:mm")}"
            clockSnap.systemClockSuspect -> "时钟待校准"
            else -> ""
        }

        val nextState = HomeRenderState(
            sessionRunning = session,
            authReady = authReady,
            manualPaused = manualPaused,
            bluetoothOn = current?.bluetoothOn,
            iPhones = current?.iPhones,
            hotspotOn = current?.hotspot,
            readiness = current?.readiness,
            hotspotMode = mode,
            profileSaved = profileSaved,
            phoneAddress = phoneAddress,
            phoneName = phoneName,
            autoConnect = DiPlayPreferences.autoConnect(this),
            autoStartHotspot = DiPlayPreferences.autoStartHotspot(this),
            autoStartOnBoot = AirPlayPersistence.loadAutoStartOnBoot(this),
            silentBackground = AirPlayPersistence.loadSilentBackgroundConnect(this),
            carBluetoothAudio = AirPlayPersistence.loadCarBluetoothAudio(this),
            nightModePolicy = AirPlayPersistence.loadNightModePolicy(this),
            wirelessEnabled = AirPlayPersistence.loadWirelessEnabled(this),
            trustedCount = DiPlayPreferences.trustedPhones(this).size,
            clockBadgeText = clockBadge,
            clockSuspect = clockSnap.systemClockSuspect && !clockSnap.calibrated,
        )
        if (!force && nextState == lastRenderedState) return
        lastRenderedState = nextState

        renderState(nextState)
    }

    private fun renderState(state: HomeRenderState) {
        // Hero dot & headline
        val (dotColor, headline) = when {
            !state.authReady -> LegacyUiTheme.DANGER to "认证信息加载失败"
            state.sessionRunning -> LegacyUiTheme.OK to "CarPlay 已连接"
            state.manualPaused -> LegacyUiTheme.WARN to "已手动断开 · 自动连接暂停"
            state.readiness == AutoConnectSelfCheck.Readiness.READY -> LegacyUiTheme.OK to "已就绪 · 可一键连接"
            state.readiness == null -> LegacyUiTheme.BUSY to "正在读取车机状态…"
            state.readiness == AutoConnectSelfCheck.Readiness.AUTO_CONNECT_OFF ->
                LegacyUiTheme.ACCENT to "准备就绪 · 点击连接 CarPlay"
            else -> LegacyUiTheme.WARN to "待完成连接准备"
        }
        statusDotView.background = LegacyUiTheme.dot(dotColor)
        heroTitleView.text = headline

        if (state.clockBadgeText.isNotEmpty()) {
            clockBadgeView.visibility = View.VISIBLE
            clockBadgeView.text = state.clockBadgeText
            clockBadgeView.setTextColor(if (state.clockSuspect) LegacyUiTheme.WARN else LegacyUiTheme.OK)
        } else {
            clockBadgeView.visibility = View.GONE
        }

        // Readiness line (keeps exact "自检：" prefix for diagnostics & tests)
        applyReadiness(state)

        // Status chips
        val btText = when (state.bluetoothOn) {
            true -> "蓝牙 · 已开 (${state.iPhones ?: 0} 台)"
            false -> "蓝牙 · 未开启"
            null -> "蓝牙 · 读取中"
        }
        val btAccent = when (state.bluetoothOn) {
            true -> LegacyUiTheme.OK
            false -> LegacyUiTheme.WARN
            null -> LegacyUiTheme.MUTED
        }
        updateChip(btChipView, btText, btAccent)

        val (hsText, hsColor) = when {
            state.hotspotMode == WirelessHotspotMode.WIFI_P2P -> "热点 · 本地直连" to LegacyUiTheme.ACCENT
            state.hotspotOn == true -> "热点 · 已开启" to LegacyUiTheme.OK
            state.hotspotOn == false -> "热点 · 未开启" to LegacyUiTheme.WARN
            else -> "热点 · 检测中" to LegacyUiTheme.MUTED
        }
        updateChip(hotspotChipView, hsText, hsColor)

        val phoneText = when {
            state.phoneAddress == null -> "手机 · 未选择"
            state.trustedCount > 1 -> "手机 · ${state.phoneName}（+${state.trustedCount - 1}）"
            else -> "手机 · ${state.phoneName}"
        }
        updateChip(
            phoneChipView,
            phoneText,
            if (state.phoneAddress != null) LegacyUiTheme.TEXT else LegacyUiTheme.WARN,
        )

        val audioText = if (state.carBluetoothAudio) "音频 · 车机蓝牙" else "音频 · CarPlay"
        updateChip(audioChipView, audioText, LegacyUiTheme.ACCENT)

        // Setup badge & buttons
        val needsSetup = state.phoneAddress == null || !state.profileSaved
        setupBadgeView.text = if (needsSetup) "待配置" else "已配置"
        setupBadgeView.setTextColor(if (needsSetup) LegacyUiTheme.WARN else LegacyUiTheme.OK)
        setupBadgeView.background = LegacyUiTheme.rounded(
            dp(10).toFloat(),
            if (needsSetup) LegacyUiTheme.WARN_SOFT else LegacyUiTheme.OK_SOFT,
        )
        phoneButtonView.text = phoneLabel()
        hotspotRow?.visibility = if (state.hotspotMode == WirelessHotspotMode.MANUAL) View.VISIBLE else View.GONE

        // CTA buttons
        connectButton.text = if (state.sessionRunning) "打开 CarPlay" else "连接 CarPlay"
        connectButton.isEnabled = state.sessionRunning || state.authReady
        connectButton.alpha = if (connectButton.isEnabled) 1f else 0.45f
        disconnectButton.isEnabled = state.sessionRunning
        disconnectButton.alpha = if (state.sessionRunning) 1f else 0.45f

        // Switches & quick values
        updatingSwitches = true
        try {
            if (autoConnectSwitch.isChecked != state.autoConnect) autoConnectSwitch.isChecked = state.autoConnect
            if (autoHotspotSwitch.isChecked != state.autoStartHotspot) autoHotspotSwitch.isChecked = state.autoStartHotspot
            if (bootSwitch.isChecked != state.autoStartOnBoot) bootSwitch.isChecked = state.autoStartOnBoot
            if (silentSwitch.isChecked != state.silentBackground) silentSwitch.isChecked = state.silentBackground
            if (carBtAudioSwitch.isChecked != state.carBluetoothAudio) carBtAudioSwitch.isChecked = state.carBluetoothAudio
        } finally {
            updatingSwitches = false
        }

        nightModeValueView.text = when (state.nightModePolicy) {
            NightModePolicy.AUTO_TIME -> "按时间自动"
            NightModePolicy.FOLLOW_SYSTEM -> "跟随车机"
            NightModePolicy.ALWAYS_DARK -> "始终深色"
            NightModePolicy.ALWAYS_LIGHT -> "始终浅色"
        }
        hotspotModeValueView.text = if (state.hotspotMode == WirelessHotspotMode.WIFI_P2P) {
            "本地直连"
        } else {
            "车机原厂热点"
        }
    }

    private fun applySnapshot(@Suppress("UNUSED_PARAMETER") next: StatusSnapshot) {
        if (isFinishing) return
        refreshStatus()
    }

    private fun applyReadiness(state: HomeRenderState) {
        if (!state.authReady) {
            readinessView.text = "自检：认证信息不可用，无法连接 CarPlay"
            readinessView.setTextColor(LegacyUiTheme.DANGER)
            return
        }
        if (state.manualPaused) {
            readinessView.text = "自检：已手动断开，自动连接暂停中"
            readinessView.setTextColor(LegacyUiTheme.WARN)
            return
        }
        readinessView.text = when (state.readiness) {
            null -> "自检：正在读取状态…"
            AutoConnectSelfCheck.Readiness.AUTO_CONNECT_OFF -> "自检：自动连接已关闭（可手动点连接）"
            AutoConnectSelfCheck.Readiness.PROFILE_INCOMPLETE -> "自检：还没有保存车机热点信息"
            AutoConnectSelfCheck.Readiness.NO_PHONE -> "自检：还没有选择 iPhone"
            AutoConnectSelfCheck.Readiness.BLUETOOTH_OFF -> "自检：蓝牙未开启"
            AutoConnectSelfCheck.Readiness.HOTSPOT_OFF -> "自检：车机热点未开启（可开启右侧自动开关）"
            AutoConnectSelfCheck.Readiness.READY -> "自检：就绪，可以连接"
        }
        readinessView.setTextColor(
            when (state.readiness) {
                AutoConnectSelfCheck.Readiness.READY -> LegacyUiTheme.OK
                AutoConnectSelfCheck.Readiness.AUTO_CONNECT_OFF, null -> LegacyUiTheme.MUTED
                else -> LegacyUiTheme.WARN
            },
        )
    }

    private fun readSnapshot(context: android.content.Context): StatusSnapshot {
        val adapter = systemService(BluetoothManager::class.java, "bluetooth")?.adapter
        val bluetoothOn = runCatching { adapter?.isEnabled == true }.getOrDefault(false)
        val iPhones = runCatching {
            adapter?.bondedDevices?.count { LegacyAutoSetup.matchesIphoneName(it) } ?: 0
        }.getOrDefault(0)
        val mode = AirPlayPersistence.loadWirelessHotspotMode(context.applicationContext)
        val hotspot = if (mode == WirelessHotspotMode.MANUAL) {
            CarHotspotStatus.isEnabled(context) ?: CarHotspotTools.readState(context)?.let {
                it == CarHotspotState.ENABLED
            }
        } else {
            null
        }
        val phoneBtConnected = if (bluetoothOn) {
            LegacyAutoSetup.isSelectedPhoneConnected(context)
        } else {
            false
        }
        return StatusSnapshot(
            bluetoothOn = bluetoothOn,
            iPhones = iPhones,
            hotspot = hotspot,
            phoneBtConnected = phoneBtConnected,
            readiness = AutoConnectSelfCheck.evaluate(context, mode, bluetoothOn, hotspot),
        )
    }

    private fun phoneLabel(): String =
        "选择 iPhone · " + DiPlayPreferences.phoneName(this)

    // ---- actions --------------------------------------------------------------------------

    private fun maybeAutoConnect() {
        if (CarPlayBackgroundSession.hasSession()) return
        if (!DiPlayPreferences.autoConnect(this)) return
        val nowWall = System.currentTimeMillis()
        val paused = DiPlayPreferences.isManualDisconnectPaused(this, nowWallMs = nowWall)
        val pausedUntilWall = if (paused) nowWall + 60_000L else 0L
        val wakeGen = AutoConnectTriggerState.btWakeGeneration.get()
        if (wakeGen != observedBtWakeGen) {
            observedBtWakeGen = wakeGen
            if (!paused) {
                attempts = 0
                lastAttemptAt = 0L
            }
        }
        val phoneBtOnline = snapshot?.phoneBtConnected ?: AutoConnectTriggerState.lastKnownPhoneBtConnected
        if (!AutoConnectPause.mayRetryTwoTier(
                nowMillis = nowWall,
                pausedUntilMillis = pausedUntilWall,
                lastAttemptAtMillis = lastAttemptAt,
                attempts = attempts,
                phoneBluetoothOnline = phoneBtOnline,
            )
        ) {
            return
        }
        lastAttemptAt = nowWall
        attempts += 1
        autoHotspotStartAttempted = false
        autoConnectSteps = 0
        AutoConnectDiagnostics.record(this, "start", "attempt=$attempts")
        handler.postDelayed(autoConnectStep, 200L)
    }

    private val autoConnectStep = object : Runnable {
        override fun run() {
            if (isFinishing) return
            if (++autoConnectSteps > AUTO_CONNECT_MAX_STEPS) {
                AutoConnectDiagnostics.record(applicationContext, "gave-up", "steps=$autoConnectSteps")
                return
            }
            val mode = AirPlayPersistence.loadWirelessHotspotMode(applicationContext)
            val profileSaved = mode != WirelessHotspotMode.MANUAL ||
                ManualHotspotValidation.error(
                    AirPlayPersistence.loadManualHotspotSsid(applicationContext),
                    AirPlayPersistence.loadManualHotspotPassphrase(applicationContext),
                ) == null
            val phoneSelected = DiPlayPreferences.phoneAddress(applicationContext) != null
            val running = CarPlayBackgroundSession.hasSession()
            val autoStartHotspot = DiPlayPreferences.autoStartHotspot(applicationContext)
            val context = applicationContext
            worker.execute {
                val state = readHotspotState(context, mode)
                val action = AutoConnectPolicy.decide(
                    hotspotMode = mode,
                    hotspotState = state,
                    autoStartHotspot = autoStartHotspot,
                    hotspotProfileSaved = profileSaved,
                    phoneSelected = phoneSelected,
                    sessionRunning = running,
                )
                handler.post { applyAutoConnectAction(action, state) }
            }
        }
    }

    private fun applyAutoConnectAction(action: AutoConnectAction, state: CarHotspotState?) {
        if (isFinishing) return
        AutoConnectDiagnostics.action(this, action.name)
        when (action) {
            AutoConnectAction.SKIP -> Unit
            AutoConnectAction.CONNECT -> {
                AutoConnectDiagnostics.record(this, "connect", "hotspot=${state ?: "unknown"}")
                connectWhenReady()
            }
            AutoConnectAction.WAIT_FOR_HOTSPOT -> {
                AutoConnectDiagnostics.record(this, "wait-hotspot", "hotspot=$state")
                handler.postDelayed(autoConnectStep, 2_000L)
            }
            AutoConnectAction.START_HOTSPOT -> startHotspotForAutoConnect()
            AutoConnectAction.NEEDS_SETUP -> {
                AutoConnectDiagnostics.record(this, "needs-setup", "hotspot=${state ?: "unknown"}")
                toast(
                    if (DiPlayPreferences.phoneAddress(this) == null) "请先选择已配对的 iPhone"
                    else "请先读取并保存车机热点信息",
                )
            }
        }
    }

    private fun readHotspotState(context: android.content.Context, mode: WirelessHotspotMode): CarHotspotState? {
        if (mode != WirelessHotspotMode.MANUAL) return null
        CarHotspotTools.readState(context)?.let { return it }
        return when (CarHotspotStatus.isEnabled(context)) {
            true -> CarHotspotState.ENABLED
            false -> CarHotspotState.DISABLED
            null -> null
        }
    }

    private fun startHotspotForAutoConnect() {
        if (autoHotspotStartAttempted) {
            AutoConnectDiagnostics.record(this, "start-hotspot-skipped")
            toast("车机热点未能自动开启，请手动开启后点连接")
            return
        }
        autoHotspotStartAttempted = true
        AutoConnectDiagnostics.record(this, "start-hotspot")
        val context = applicationContext
        worker.execute {
            val result = runCatching {
                CarHotspotTools.start(
                    context,
                    timeoutMillis = 20_000L,
                    disableWifiClientFirst = AirPlayPersistence.loadDisableWifiBeforeAp(context),
                )
            }
            handler.post {
                when (val outcome = result.getOrNull()) {
                    is CarHotspotStartResult.Enabled, is CarHotspotStartResult.AlreadyEnabled -> {
                        AutoConnectDiagnostics.record(this, "hotspot-enabled")
                        handler.postDelayed(autoConnectStep, 300L)
                    }
                    else -> {
                        val failure = (outcome as? CarHotspotStartResult.Failure)?.reason
                        val reason = failure?.name
                            ?: result.exceptionOrNull()?.javaClass?.simpleName
                            ?: "unknown"
                        AutoConnectDiagnostics.record(this, "hotspot-failed", reason)
                        val msg = failure?.let { LegacyErrorCopy.forHotspotFailure(it).summary }
                            ?: "车机热点开启失败（$reason）"
                        toast("自动开启热点失败：$msg")
                    }
                }
            }
        }
    }

    /** Cold boots enable the radio a few seconds after launch; wait before giving up. */
    private fun connectWhenReady() {
        val context = applicationContext
        worker.execute {
            val adapter = systemService(BluetoothManager::class.java, "bluetooth")?.adapter
            val deadline = System.nanoTime() + 20_000_000_000L
            while (adapter != null && !runCatching { adapter.isEnabled }.getOrDefault(false) &&
                System.nanoTime() < deadline
            ) {
                Thread.sleep(500L)
            }
            handler.post { if (!isFinishing) connect() }
        }
    }

    private fun connect() {
        DiPlayPreferences.clearManualDisconnectPause(this)
        CarPlayBackgroundSession.pruneIfClosed()
        if (CarPlayBackgroundSession.hasSession()) {
            openProjectionNow(reuseExisting = true)
            return
        }
        val wireless = AirPlayPersistence.loadWirelessEnabled(this)
        if (!wireless) {
            openProjectionNow(reuseExisting = false)
            return
        }
        if (DiPlayPreferences.phoneAddress(this) == null) {
            toast("请先选择已配对的 iPhone")
            choosePhone()
            return
        }
        if (AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
            snapshot?.hotspot == false
        ) {
            toast("正在打开车机热点…")
            val context = applicationContext
            worker.execute {
                val result = runCatching {
                    CarHotspotTools.start(
                        context,
                        timeoutMillis = 20_000L,
                        disableWifiClientFirst = AirPlayPersistence.loadDisableWifiBeforeAp(context),
                    )
                }
                val ready = when (result.getOrNull()) {
                    is CarHotspotStartResult.Enabled, is CarHotspotStartResult.AlreadyEnabled -> true
                    else -> false
                }
                if (!ready) {
                    AutoConnectDiagnostics.record(
                        context,
                        "manual-hotspot-failed",
                        (result.getOrNull() as? CarHotspotStartResult.Failure)?.reason?.name
                            ?: result.exceptionOrNull()?.javaClass?.simpleName ?: "unknown",
                    )
                }
                handler.post {
                    if (isFinishing) return@post
                    if (ready) {
                        openProjectionNow(reuseExisting = false)
                    } else {
                        val failure = (result.getOrNull() as? CarHotspotStartResult.Failure)?.reason
                        val explained = failure?.let { LegacyErrorCopy.forHotspotFailure(it) }
                        toast(explained?.summary ?: "无法自动打开车机热点，请手动开启后再点连接")
                    }
                }
            }
            return
        }
        openProjectionNow(reuseExisting = false)
    }

    private fun openProjectionNow(reuseExisting: Boolean = false) {
        val intent = Intent(this, CarPlayHostActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        if (!reuseExisting) {
            val wireless = AirPlayPersistence.loadWirelessEnabled(this)
            intent.putExtra(EXTRA_TRANSPORT_WIRELESS, wireless)
        }
        startActivity(intent)
    }

    private fun disconnect() {
        DiPlayPreferences.pauseManualDisconnect(this)
        attempts = 0
        lastAttemptAt = 0L
        CarPlayBackgroundSession.stop { runOnUiThread { refreshStatus(force = true) } }
    }

    private fun choosePhone() {
        val adapter = systemService(BluetoothManager::class.java, "bluetooth")?.adapter
        if (adapter == null || !adapter.isEnabled) {
            AlertDialog.Builder(this)
                .setTitle("蓝牙未开启")
                .setMessage("请先在车机设置中打开蓝牙并配对 iPhone。")
                .setPositiveButton("打开蓝牙设置") { _, _ ->
                    runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        val selectedAddress = DiPlayPreferences.phoneAddress(this)
        val devices = runCatching {
            adapter.bondedDevices.orEmpty().sortedWith(
                compareByDescending<android.bluetooth.BluetoothDevice> { LegacyAutoSetup.isDeviceConnected(it) }
                    .thenByDescending { LegacyAutoSetup.matchesIphoneName(it) }
                    .thenBy { (LegacyAutoSetup.deviceDisplayName(it) ?: "").lowercase() },
            )
        }.getOrDefault(emptyList())
        if (devices.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("没有已配对的 iPhone")
                .setMessage("在 iPhone 上打开设置 → 蓝牙，与本车机配对后回到这里。")
                .setPositiveButton("知道了", null)
                .show()
            return
        }
        val labels = devices.map { device ->
            val name = LegacyAutoSetup.deviceDisplayName(device) ?: "已配对设备"
            val prefix = if (selectedAddress != null && selectedAddress.equals(device.address, ignoreCase = true)) "✓ " else ""
            val suffix = if (LegacyAutoSetup.isDeviceConnected(device)) "（已连接）" else ""
            "$prefix$name$suffix"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择 iPhone")
            .setItems(labels) { _, index ->
                val device = devices[index]
                val cleanName = LegacyAutoSetup.deviceDisplayName(device) ?: "iPhone"
                DiPlayPreferences.savePhone(this, device.address, cleanName)
                refreshStatus(force = true)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDiagnostics() {
        worker.execute {
            val report = AutoConnectSelfCheck.report(applicationContext) + "\n\n" +
                PhoneSyncedClock.diagnosticSummary(applicationContext) + "\n\n" +
                StartupDiagnosticSnapshot.report(applicationContext) + "\n\n" +
                AutoConnectDiagnostics.report(applicationContext)
            handler.post {
                if (isFinishing) return@post
                val text = TextView(this).apply {
                    this.text = report
                    textSize = 14f
                    setTextColor(LegacyUiTheme.TEXT)
                    setPadding(dp(20), dp(16), dp(20), dp(16))
                }
                AlertDialog.Builder(this)
                    .setTitle("连接自检")
                    .setView(ScrollView(this).apply { addView(text) })
                    .setPositiveButton("关闭", null)
                    .show()
            }
        }
    }

    private fun readHotspot() {
        if (!busy.compareAndSet(false, true)) return
        worker.execute {
            val result = CarHotspotTools.read(applicationContext)
            handler.post {
                busy.set(false)
                when (result) {
                    is CarHotspotReadResult.Available -> {
                        AirPlayPersistence.saveManualHotspotProfile(
                            this,
                            result.configuration.ssid,
                            result.configuration.passphrase,
                            result.configuration.security,
                            result.configuration.band
                                ?: com.shilapi.xcertplay.orchestration.ManualHotspotBand.AUTO,
                            result.configuration.channel ?: 0,
                        )
                        AirPlayPersistence.saveWirelessHotspotMode(this, WirelessHotspotMode.MANUAL)
                        toast("已保存车机热点：" + result.configuration.ssid)
                        refreshStatus(force = true)
                    }
                    is CarHotspotReadResult.Failure -> {
                        val explained = LegacyErrorCopy.forHotspotFailure(result.reason)
                        if (explained.canManualHotspot) {
                            AlertDialog.Builder(this)
                                .setTitle("无法自动读取热点信息")
                                .setMessage("${explained.summary}\n\n${explained.suggestion}")
                                .setPositiveButton("手动填写热点") { _, _ ->
                                    LegacySettingsDialogs.showManualHotspotEditor(this) {
                                        refreshStatus(force = true)
                                    }
                                }
                                .setNegativeButton("取消", null)
                                .show()
                        } else {
                            toast("${explained.summary}：${explained.suggestion}")
                        }
                    }
                }
            }
        }
    }

    private fun startHotspot() {
        if (!busy.compareAndSet(false, true)) return
        worker.execute {
            val result = CarHotspotTools.start(
                applicationContext,
                timeoutMillis = 20_000L,
                disableWifiClientFirst = AirPlayPersistence.loadDisableWifiBeforeAp(applicationContext),
            )
            handler.post {
                busy.set(false)
                val message = when (result) {
                    is CarHotspotStartResult.Enabled -> "车机热点已开启"
                    is CarHotspotStartResult.AlreadyEnabled -> "车机热点本来就是开启的"
                    is CarHotspotStartResult.Failure -> {
                        val explained = LegacyErrorCopy.forHotspotFailure(result.reason)
                        "${explained.summary}（${explained.suggestion}）"
                    }
                }
                toast(message)
                refreshStatus(force = true)
            }
        }
    }

    private fun versionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "dev"
    }.getOrDefault("dev")

    // ---- view builders --------------------------------------------------------------------

    private fun cardContainer(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = LegacyUiTheme.rounded(
            radiusPx = dp(18).toFloat(),
            fill = LegacyUiTheme.SURFACE,
            stroke = LegacyUiTheme.BORDER,
            strokeWidthPx = dp(1),
        )
    }

    private fun statusChip(initialText: String): TextView = TextView(this).apply {
        text = initialText
        textSize = 13f * uiScale
        setTextColor(LegacyUiTheme.MUTED)
        typeface = LegacyUiTheme.typefaceMedium()
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(11), dp(7), dp(11), dp(7))
        background = LegacyUiTheme.rounded(
            radiusPx = dp(11).toFloat(),
            fill = LegacyUiTheme.SURFACE_ALT,
            stroke = LegacyUiTheme.BORDER,
            strokeWidthPx = dp(1),
        )
    }

    private fun updateChip(chip: TextView, label: String, color: Int) {
        if (chip.text?.toString() != label) chip.text = label
        chip.setTextColor(color)
    }

    private fun headerPillButton(title: String, click: () -> Unit): Button = Button(this).apply {
        text = title
        isAllCaps = false
        textSize = 14f * uiScale
        typeface = LegacyUiTheme.typefaceMedium()
        setTextColor(LegacyUiTheme.TEXT)
        setPadding(dp(16), 0, dp(16), 0)
        background = LegacyUiTheme.pressableRounded(
            radiusPx = dp(14).toFloat(),
            normalFill = LegacyUiTheme.SURFACE,
            pressedFill = LegacyUiTheme.SURFACE_PRESSED,
            stroke = LegacyUiTheme.BORDER_STRONG,
            strokeWidthPx = dp(1),
        )
        setOnClickListener { click() }
    }

    private fun primaryButton(title: String, click: () -> Unit): Button = Button(this).apply {
        text = title
        isAllCaps = false
        textSize = 18f * uiScale
        typeface = LegacyUiTheme.typefaceMedium()
        setTextColor(LegacyUiTheme.TEXT_ON_ACCENT)
        background = LegacyUiTheme.pressableRounded(
            radiusPx = dp(16).toFloat(),
            normalFill = LegacyUiTheme.ACCENT,
            pressedFill = LegacyUiTheme.ACCENT_PRESSED,
            stroke = LegacyUiTheme.ACCENT,
            strokeWidthPx = dp(1),
        )
        setOnClickListener { click() }
    }

    private fun dangerButton(title: String, click: () -> Unit): Button = Button(this).apply {
        text = title
        isAllCaps = false
        textSize = 16f * uiScale
        typeface = LegacyUiTheme.typefaceMedium()
        setTextColor(LegacyUiTheme.DANGER)
        background = LegacyUiTheme.pressableRounded(
            radiusPx = dp(16).toFloat(),
            normalFill = LegacyUiTheme.DANGER_SOFT,
            pressedFill = LegacyUiTheme.DANGER_PRESSED,
            stroke = LegacyUiTheme.DANGER,
            strokeWidthPx = dp(1),
        )
        setOnClickListener { click() }
    }

    private fun secondaryButton(title: String, click: () -> Unit): Button = Button(this).apply {
        text = title
        isAllCaps = false
        textSize = 15f * uiScale
        typeface = LegacyUiTheme.typefaceMedium()
        setTextColor(LegacyUiTheme.TEXT)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(14), 0, dp(14), 0)
        background = LegacyUiTheme.pressableRounded(
            radiusPx = dp(13).toFloat(),
            normalFill = LegacyUiTheme.SURFACE_ALT,
            pressedFill = LegacyUiTheme.SURFACE_PRESSED,
            stroke = LegacyUiTheme.BORDER_STRONG,
            strokeWidthPx = dp(1),
        )
        setOnClickListener { click() }
    }

    private fun addToggleRow(
        parent: LinearLayout,
        title: String,
        first: Boolean = false,
        onToggle: (Boolean) -> Unit,
    ): Switch {
        if (!first) parent.addView(LegacyUiTheme.divider(this))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(2), dp(8), dp(2), dp(8))
        }
        val label = text(title, 15, LegacyUiTheme.TEXT)
        val sw = Switch(this).apply {
            contentDescription = title
            setOnCheckedChangeListener { _, checked ->
                if (!updatingSwitches) onToggle(checked)
            }
        }
        row.setOnClickListener { sw.toggle() }
        row.addView(label, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(10) })
        row.addView(sw)
        parent.addView(row, if (first) marginTop(6) else LinearLayout.LayoutParams(MATCH, WRAP))
        return sw
    }

    private fun addValueRow(parent: LinearLayout, title: String, click: () -> Unit): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(6), dp(8), dp(6), dp(8))
            background = LegacyUiTheme.pressableRounded(
                radiusPx = dp(10).toFloat(),
                normalFill = android.graphics.Color.TRANSPARENT,
                pressedFill = LegacyUiTheme.SURFACE_PRESSED,
            )
            setOnClickListener { click() }
        }
        row.addView(text(title, 15, LegacyUiTheme.TEXT), LinearLayout.LayoutParams(0, WRAP, 1f))
        val value = text("", 14, LegacyUiTheme.ACCENT, bold = true)
        row.addView(value)
        row.addView(text("  ›", 16, LegacyUiTheme.DIM))
        parent.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        return value
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size * uiScale
        setTextColor(color)
        typeface = if (bold) LegacyUiTheme.typefaceMedium() else LegacyUiTheme.typefaceRegular()
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun sectionTitle(value: String) = text(value, 13, LegacyUiTheme.ACCENT, bold = true)

    private fun marginTop(value: Int) = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(value) }

    private fun space(width: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(width, 1) }

    private fun dp(value: Int) = LegacyUiTheme.dp(this, value, uiScale)

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private companion object {
        const val AUTO_CONNECT_MAX_STEPS = 24
        const val STATUS_POLL_MILLIS = 2_000L
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
