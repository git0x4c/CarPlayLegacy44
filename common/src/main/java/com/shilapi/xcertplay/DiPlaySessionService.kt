package com.shilapi.xcertplay

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.CarPlayDisplayScale
import com.shilapi.xcertplay.airplay.CarPlayMediaEngine
import com.shilapi.xcertplay.compat.PendingIntentCompat
import com.shilapi.xcertplay.compat.systemService
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.legacy.LegacyAutoSetup
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.media.H52VideoCapabilities
import com.shilapi.xcertplay.network.CarHotspotStartResult
import com.shilapi.xcertplay.network.CarHotspotState
import com.shilapi.xcertplay.network.CarHotspotStatus
import com.shilapi.xcertplay.network.CarHotspotTools
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.CarPlayRuntimeConfig
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.ManualHotspotValidation
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps an explicitly started connection alive when another car app is in the foreground,
 * and optionally performs silent background bring-up until the CarPlay session is active.
 */
class DiPlaySessionService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val silentStarting = AtomicBoolean(false)
    @Volatile private var destroyed = false
    @Volatile private var silentController: CarPlayController? = null
    @Volatile private var silentSink: AndroidMediaSink? = null
    private var screenOnReceiver: BroadcastReceiver? = null
    private val silentTimeout = Runnable {
        if (CarPlayBackgroundSession.isOwner(this) && !CarPlayBackgroundSession.active) {
            AutoConnectDiagnostics.record(applicationContext, "silent-timeout")
            stopSilentOwnedSession()
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        destroyed = false
        registerScreenOnReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            mainHandler.removeCallbacks(silentTimeout)
            DiPlayPreferences.pauseManualDisconnect(applicationContext)
            CarPlayBackgroundSession.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        val silent = intent?.action == ACTION_SILENT_CONNECT
        val manager = systemService(NotificationManager::class.java, "notification")
            ?: return START_NOT_STICKY
        val piFlags = PendingIntentCompat.updateCurrentImmutableFlags()
        val open = PendingIntent.getActivity(this, 0, Intent(this, CarPlayHostActivity::class.java), piFlags)
        val stop = PendingIntent.getService(this, 1, Intent(this, DiPlaySessionService::class.java).setAction(ACTION_STOP), piFlags)
        val contentText = if (silent) "正在后台等待连接 CarPlay…" else "CarPlay connection running"
        val notification = notificationBuilder(manager)
            .setSmallIcon(R.drawable.ic_diplay_notification)
            .setContentTitle("CarPlayLegacy44")
            .setContentText(contentText)
            .setContentIntent(open).setOngoing(true)
            .addAction(0, "Disconnect", stop)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (Build.VERSION.SDK_INT >= 30 && com.shilapi.xcertplay.compat.ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (AirPlayPersistence.loadLocationReportingEnabled(this) &&
                com.shilapi.xcertplay.compat.ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            startForeground(1, notification, types)
        } else {
            startForeground(1, notification)
        }
        if (silent) {
            startSilentConnectAsync()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // BYD's recents force-stops the package ~10 ms after removing the task: end guidance first.
        com.shilapi.xcertplay.hud.BydNavigationOutputs.endNow()
        CarPlayBackgroundSession.stop()
        stopSelf()
    }

    override fun onDestroy() {
        destroyed = true
        mainHandler.removeCallbacks(silentTimeout)
        unregisterScreenOnReceiver()
        if (CarPlayBackgroundSession.isOwner(this)) {
            stopSilentOwnedSession()
        }
        super.onDestroy()
    }

    private fun startSilentConnectAsync() {
        if (CarPlayBackgroundSession.hasSession()) return
        if (!silentStarting.compareAndSet(false, true)) return
        val app = applicationContext
        Thread(
            {
                try {
                    runSilentConnect(app)
                } catch (error: Throwable) {
                    Log.w(TAG, "Silent background connect failed", error)
                    AutoConnectDiagnostics.record(app, "silent-failed", error.javaClass.simpleName)
                    mainHandler.post {
                        if (CarPlayBackgroundSession.isOwner(this@DiPlaySessionService)) {
                            stopSilentOwnedSession()
                        }
                        if (!CarPlayBackgroundSession.hasSession()) stopSelf()
                    }
                } finally {
                    silentStarting.set(false)
                }
            },
            "carplay-silent-connect",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun runSilentConnect(app: Context) {
        if (destroyed || CarPlayBackgroundSession.hasSession()) return
        DiPlayBootstrap.ensure(app)
        awaitBluetoothAdapterEnabled(app, timeoutMillis = 20_000L)
        if (destroyed || CarPlayBackgroundSession.hasSession()) return

        LegacyAutoSetup.tryAutoSelectSingleIphone(app)
        LegacyAutoSetup.tryAutoReadHotspotProfile(app)

        val mode = AirPlayPersistence.loadWirelessHotspotMode(app)
        val profileSaved = mode != WirelessHotspotMode.MANUAL ||
            ManualHotspotValidation.error(
                AirPlayPersistence.loadManualHotspotSsid(app),
                AirPlayPersistence.loadManualHotspotPassphrase(app),
            ) == null
        val phoneAddress = DiPlayPreferences.phoneAddress(app)
        var decision = evaluateSilentDecision(app, mode, profileSaved, phoneAddress)
        var hotspotWaitSteps = 0
        while (decision == AutoConnectAction.WAIT_FOR_HOTSPOT &&
            hotspotWaitSteps++ < SILENT_HOTSPOT_WAIT_STEPS &&
            !destroyed &&
            !CarPlayBackgroundSession.hasSession()
        ) {
            Thread.sleep(2_000L)
            decision = evaluateSilentDecision(app, mode, profileSaved, phoneAddress)
        }
        if (destroyed || CarPlayBackgroundSession.hasSession()) return
        if (decision == AutoConnectAction.SKIP || decision == AutoConnectAction.NEEDS_SETUP) {
            AutoConnectDiagnostics.record(app, "silent-aborted", decision.name)
            mainHandler.post { if (!CarPlayBackgroundSession.hasSession()) stopSelf() }
            return
        }
        if (decision == AutoConnectAction.START_HOTSPOT) {
            val disableWifi = AirPlayPersistence.loadDisableWifiBeforeAp(app)
            var ready = isHotspotStarted(
                CarHotspotTools.start(app, timeoutMillis = 20_000L, disableWifiClientFirst = disableWifi),
            )
            if (!ready && !destroyed) {
                Thread.sleep(2_500L)
                if (!destroyed && !CarPlayBackgroundSession.hasSession()) {
                    ready = isHotspotStarted(
                        CarHotspotTools.start(app, timeoutMillis = 20_000L, disableWifiClientFirst = disableWifi),
                    )
                }
            }
            if (destroyed || CarPlayBackgroundSession.hasSession()) return
            if (!ready) {
                AutoConnectDiagnostics.record(app, "silent-hotspot-failed")
                mainHandler.post { if (!CarPlayBackgroundSession.hasSession()) stopSelf() }
                return
            }
            LegacyAutoSetup.trySelfHealHotspotProfile(app)
        }

        val (savedW, savedH) = AirPlayPersistence.loadMaximumDetectedDisplay(app)
        val dm = app.resources.displayMetrics
        val winW = if (savedW > 0 && savedH > 0) savedW else dm.widthPixels.coerceAtLeast(800)
        val winH = if (savedW > 0 && savedH > 0) savedH else dm.heightPixels.coerceAtLeast(480)
        val scaleTenths = AirPlayPersistence.loadDisplayScaleTenths(app)
        val fps = AirPlayPersistence.loadFps(app)
        val hevc = AirPlayPersistence.loadHevcEnabled(app) && H52VideoCapabilities.supportsHevc()
        val carBtAudio = AirPlayPersistence.loadCarBluetoothAudio(app)
        val physical = AirPlayDisplaySettings.resolvePhysicalSizeMm(
            currentWidthPixels = winW,
            currentHeightPixels = winH,
            maximumWidthPixels = maxOf(savedW, winW),
            maximumHeightPixels = maxOf(savedH, winH),
            referenceMillimeters = AirPlayPersistence.loadWidthPhysicalMm(app),
            basis = AirPlayPersistence.loadPhysicalSizeBasis(app),
        )
        val baseDisplay = AirPlayDisplayConfig(
            widthPixels = winW,
            heightPixels = winH,
            widthPhysicalMm = physical.widthMm,
            heightPhysicalMm = physical.heightMm,
            fps = fps,
        )
        val mainDisplay = CarPlayDisplayScale.apply(baseDisplay, scaleTenths)
        val identity = AirPlayPersistence.loadIdentity(app)
        val deviceId = DiPlayBootstrap.deviceId(identity)
        val manufacturer = AirPlayPersistence.loadManufacturer(app).trim().ifBlank { AirPlayPersistence.DEFAULT_MANUFACTURER }
        val model = AirPlayPersistence.loadModel(app).trim().ifBlank { AirPlayPersistence.DEFAULT_MODEL }
        val airPlayConfig = AirPlayConfig(
            deviceName = "DiPlay",
            deviceId = deviceId,
            btMac = DiPlayBluetooth.localAddress(app) ?: deviceId,
            sourceVersion = "950.7.1",
            main = mainDisplay,
            rightHandDrive = AirPlayPersistence.loadRightHandDrive(app),
            hevc = hevc,
            disableAudioOutput = carBtAudio,
            microphone = !carBtAudio &&
                com.shilapi.xcertplay.compat.ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            manufacturer = manufacturer,
            model = model,
            oemLabel = AirPlayPersistence.loadOemLabel(app),
        )
        val runtimeConfig = CarPlayRuntimeConfig(
            mfiTarget = com.shilapi.xcertplay.orchestration.MfiTarget.LOCAL,
            identification = Iap2IdentificationConfig(
                name = "DiPlay",
                modelIdentifier = model,
                manufacturer = manufacturer,
                serialNumber = "DIPLAY-" + deviceId.replace(":", ""),
                firmwareVersion = "0.1.0",
                hardwareVersion = "1.0",
                carPlayUsbInterfaceNumber = 3,
                locationInformationEnabled = false,
            ),
            label = "DiPlay",
            hostName = "diplay-" + deviceId.replace(":", "").lowercase(),
            hostMac = deviceId.split(":").map { it.toInt(16).toByte() }.toByteArray(),
            transport = CarPlayTransport.WIRELESS,
            wirelessHotspotMode = mode,
            manualHotspotSsid = AirPlayPersistence.loadManualHotspotSsid(app),
            manualHotspotPassphrase = AirPlayPersistence.loadManualHotspotPassphrase(app),
            manualHotspotBand = AirPlayPersistence.loadManualHotspotBand(app),
            manualHotspotChannel = AirPlayPersistence.loadManualHotspotChannel(app),
            manualHotspotSecurity = AirPlayPersistence.loadManualHotspotSecurity(app),
            wirelessBluetoothDeviceAddress = phoneAddress,
            locationReportingEnabled = false,
            autoStartManualHotspot = DiPlayPreferences.autoStartHotspot(app),
            unattendedStart = true,
            fallbackToManualHotspotOnP2pFailure = AirPlayPersistence.loadHotspotP2pFallbackToManual(app),
            disableWifiBeforeAp = AirPlayPersistence.loadDisableWifiBeforeAp(app),
        )
        val sink = AndroidMediaSink(
            surface = null,
            videoWidth = mainDisplay.widthPixels,
            videoHeight = mainDisplay.heightPixels,
            preferSoftwareHevcDecoder = false,
            advancedAudioChannelMapping = false,
            audioFocusEnabled = AirPlayPersistence.loadAudioFocusEnabled(app),
            mediaChannel = AirPlayPersistence.loadMediaAudioChannel(app),
            navigationChannel = AirPlayPersistence.loadNavigationAudioChannel(app),
            geelyAudioRouting = AirPlayPersistence.loadGeelyAudioRouting(app),
            geelyNavigationAlert = AirPlayPersistence.loadGeelyNavigationAlert(app),
            context = app,
            navigationStreamType = AirPlayPersistence.loadNavigationStreamType(app),
            mediaBufferMillis = AirPlayPersistence.loadMediaBufferMillis(app),
            onMediaAudioChanged = { active -> CarPlayMediaKeys.onMediaAudioChanged(active) },
        )
        val media = CarPlayMediaEngine(sink = sink, microphoneEnabled = airPlayConfig.microphone)
        val pairings = AirPlayPersistence.loadPairings(app) { id, key ->
            AirPlayPersistence.savePairing(app, id, key)
        }
        val controller = CarPlayController(
            context = app,
            config = runtimeConfig,
            airPlayConfig = airPlayConfig,
            identity = identity,
            pairings = pairings,
            listener = object : AirPlaySessionListener {
                override fun onSessionActive(session: AirPlaySession) {
                    CarPlayBackgroundSession.active = true
                    mainHandler.removeCallbacks(silentTimeout)
                    AutoConnectDiagnostics.record(app, "silent-active-promoting")
                    val launch = Intent(app, CarPlayHostActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                    runCatching { startActivity(launch) }
                }

                override fun onSessionEnded(session: AirPlaySession) {
                    CarPlayBackgroundSession.active = false
                    if (CarPlayBackgroundSession.isOwner(this@DiPlaySessionService)) {
                        mainHandler.post {
                            stopSilentOwnedSession()
                            stopSelf()
                        }
                    }
                }
            },
            media = media,
            reportStatus = { status ->
                if (status is CarPlayStatus.Failed && CarPlayBackgroundSession.isOwner(this@DiPlaySessionService)) {
                    AutoConnectDiagnostics.record(app, "silent-status-failed")
                }
            },
            loadPairRecord = { AirPlayPersistence.loadLockdownRecord(app) },
            savePairRecord = { record -> AirPlayPersistence.saveLockdownRecord(app, record) },
            clearPairRecord = { AirPlayPersistence.clearLockdownRecord(app) },
            geelyBluetoothEnabled = AirPlayPersistence.loadGeelyBluetoothConnectionEnabled(app),
        )
        controller.deviceTimeListener = { update ->
            update.toUtcEpochMillis()?.let { utcMs ->
                PhoneSyncedClock.updateFromExternal(
                    context = app,
                    utcEpochMillis = utcMs,
                    tzOffsetMinutes = update.totalTimezoneOffsetMinutes(),
                    source = "iap2",
                )
            }
        }
        controller.p2pFallbackListener = {
            if (it.contains("unsupported", ignoreCase = true)) {
                AirPlayPersistence.saveP2pFirmwareUnsupported(app, true)
            }
            AutoConnectDiagnostics.record(app, "p2p-fallback-manual")
        }
        silentController = controller
        silentSink = sink
        val display = CarPlaySessionDisplay(
            width = mainDisplay.widthPixels,
            height = mainDisplay.heightPixels,
            rotation = 0,
            hideTopBar = AirPlayPersistence.loadHideTopBar(app),
            hideBottomBar = AirPlayPersistence.loadHideBottomBar(app),
            windowWidth = winW,
            windowHeight = winH,
        )
        CarPlayBackgroundSession.store(controller, sink, winW, winH, this, display) { completion ->
            stopSilentOwnedSession(completion)
        }
        mainHandler.removeCallbacks(silentTimeout)
        mainHandler.postDelayed(silentTimeout, SILENT_CONNECT_TIMEOUT_MILLIS)
        AutoConnectDiagnostics.record(app, "silent-controller-started")
        controller.start()
    }

    private fun awaitBluetoothAdapterEnabled(app: Context, timeoutMillis: Long) {
        val adapter = runCatching {
            app.systemService(BluetoothManager::class.java, "bluetooth")?.adapter
        }.getOrNull() ?: return
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        while (!destroyed &&
            !CarPlayBackgroundSession.hasSession() &&
            !runCatching { adapter.isEnabled }.getOrDefault(false) &&
            System.nanoTime() < deadline
        ) {
            Thread.sleep(500L)
        }
    }

    private fun evaluateSilentDecision(
        app: Context,
        mode: WirelessHotspotMode,
        profileSaved: Boolean,
        phoneAddress: String?,
    ): AutoConnectAction {
        val hotspotState = if (mode == WirelessHotspotMode.MANUAL) {
            CarHotspotTools.readState(app) ?: when (CarHotspotStatus.isEnabled(app)) {
                true -> CarHotspotState.ENABLED
                false -> CarHotspotState.DISABLED
                null -> null
            }
        } else {
            null
        }
        return AutoConnectPolicy.decide(
            hotspotMode = mode,
            hotspotState = hotspotState,
            autoStartHotspot = DiPlayPreferences.autoStartHotspot(app),
            hotspotProfileSaved = profileSaved,
            phoneSelected = phoneAddress != null,
            sessionRunning = CarPlayBackgroundSession.hasSession(),
        )
    }

    private fun isHotspotStarted(result: CarHotspotStartResult): Boolean =
        result is CarHotspotStartResult.Enabled || result is CarHotspotStartResult.AlreadyEnabled

    private fun stopSilentOwnedSession(completion: () -> Unit = {}) {
        val c = silentController
        val s = silentSink
        silentController = null
        silentSink = null
        CarPlayBackgroundSession.clear(c)
        Thread(
            {
                runCatching { c?.close() }
                runCatching { c?.awaitClosed(3_000L) }
                runCatching { s?.close() }
                mainHandler.post(completion)
            },
            "carplay-silent-stop",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun registerScreenOnReceiver() {
        if (screenOnReceiver != null) return
        val receiver = AutoConnectTriggerReceiver()
        runCatching {
            registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_ON))
            screenOnReceiver = receiver
        }
    }

    private fun unregisterScreenOnReceiver() {
        val receiver = screenOnReceiver ?: return
        screenOnReceiver = null
        runCatching { unregisterReceiver(receiver) }
    }

    private fun notificationBuilder(manager: NotificationManager): Notification.Builder {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelClass = Class.forName("android.app.NotificationChannel")
            val channel = channelClass.getConstructor(
                String::class.java,
                CharSequence::class.java,
                Int::class.javaPrimitiveType,
            ).newInstance(CHANNEL, "CarPlay connection", 2)
            NotificationManager::class.java
                .getMethod("createNotificationChannel", channelClass)
                .invoke(manager, channel)
            return Notification.Builder::class.java
                .getConstructor(Context::class.java, String::class.java)
                .newInstance(this, CHANNEL)
        }
        return Notification.Builder(this)
    }

    companion object {
        private const val TAG = "DiPlaySessionService"
        const val ACTION_STOP = "com.shihab.diplay.DISCONNECT"
        const val ACTION_SILENT_CONNECT = "com.carplaylegacy44.SILENT_CONNECT"
        private const val CHANNEL = "diplay_connection"
        private const val SILENT_CONNECT_TIMEOUT_MILLIS = 90_000L
        private const val SILENT_HOTSPOT_WAIT_STEPS = 15

        fun startSilentConnect(context: Context) {
            val intent = Intent(context, DiPlaySessionService::class.java).setAction(ACTION_SILENT_CONNECT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
