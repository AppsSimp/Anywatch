package com.anywatch.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.anywatch.R
import com.anywatch.core.AnywatchSettings
import com.anywatch.core.AppProfile
import com.anywatch.core.DiscoveredDevice
import com.anywatch.core.HandoffClient
import com.anywatch.core.HandoffInnerPayload
import com.anywatch.core.HandoffMetadata
import com.anywatch.core.HandoffPayload
import com.anywatch.core.HandoffResponse
import com.anywatch.core.KtorLocalServer
import com.anywatch.core.ProfileRepository
import com.anywatch.core.ProtocolConstants
import com.anywatch.core.TtlQueueManager
import com.anywatch.core.UdpDiscoveryManager
import com.anywatch.core.WakeManager
import com.anywatch.game.GameModeController
import com.anywatch.overlay.OverlayAnimationManager
import com.anywatch.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

class AnywatchForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private lateinit var settings: AnywatchSettings
    private lateinit var profileRepository: ProfileRepository
    private lateinit var discoveryManager: UdpDiscoveryManager
    private lateinit var handoffClient: HandoffClient
    private lateinit var wakeManager: WakeManager
    private lateinit var ttlQueueManager: TtlQueueManager
    private lateinit var overlayManager: OverlayAnimationManager
    private lateinit var gameModeController: GameModeController
    private lateinit var localServer: KtorLocalServer

    private val screenUnlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_USER_PRESENT -> {
                    serviceScope.launch {
                        ttlQueueManager.drainValidAndExecute { payload ->
                            executeHandoff(payload)
                        }
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    discoveryManager.sendDiscoverNow(serviceScope)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeService = this

        settings = AnywatchSettings(applicationContext)
        profileRepository = ProfileRepository(applicationContext, settings)
        discoveryManager = UdpDiscoveryManager(applicationContext, settings)
        handoffClient = HandoffClient()
        wakeManager = WakeManager(applicationContext, settings, handoffClient)
        ttlQueueManager = TtlQueueManager(applicationContext, settings)
        overlayManager = OverlayAnimationManager(applicationContext)
        gameModeController = GameModeController(
            context = applicationContext,
            settings = settings,
            wakeManager = wakeManager,
            handoffClient = handoffClient,
            overlayManager = overlayManager
        )

        localServer = KtorLocalServer(
            context = applicationContext,
            settings = settings,
            activeAppProvider = {
                MediaListenerService.getActiveMediaInfo(applicationContext)?.packageName
                    ?: AnywatchAccessibilityService.lastForegroundPackage
            },
            onHandoffReceived = { payload ->
                if (ttlQueueManager.isDeviceLocked()) {
                    ttlQueueManager.enqueue(payload)
                    HandoffResponse(status = "queued_ttl")
                } else {
                    serviceScope.launch(Dispatchers.Main) {
                        executeHandoff(payload)
                    }
                    HandoffResponse(status = "executed")
                }
            },
            onGameModeReceived = { payload ->
                gameModeController.handleIncomingGameMode(serviceScope, payload)
            }
        )

        startForegroundCompat()

        profileRepository.initialize(serviceScope)
        discoveryManager.start(serviceScope)
        localServer.start(serviceScope)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(
            this,
            screenUnlockReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        serviceScope.launch {
            discoveryManager.devices.collect { list ->
                _devices.value = list
            }
        }

        _isRunning.value = true
        Log.i(TAG, "AnywatchForegroundService started (${settings.deviceType})")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_OPEN_PICKER -> showDevicePickerInternal()
            ACTION_REFRESH_DISCOVERY -> discoveryManager.sendDiscoverNow(serviceScope)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        _isRunning.value = false
        if (activeService === this) {
            activeService = null
        }
        runCatching { unregisterReceiver(screenUnlockReceiver) }
        localServer.stop()
        discoveryManager.stop()
        profileRepository.stop()
        wakeManager.close()
        handoffClient.close()
        overlayManager.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun showDevicePickerInternal() {
        overlayManager.showDevicePicker(
            devices = discoveryManager.devices.value,
            onSelectDevice = { target ->
                serviceScope.launch {
                    sendHandoffToDevice(target)
                }
            },
            onSelectGameMode = { targetPc ->
                serviceScope.launch {
                    gameModeController.requestStreamFromPc(targetPc)
                }
            }
        )
    }

    suspend fun sendHandoffToDevice(target: DiscoveredDevice): Result<HandoffResponse> {
        val media = MediaListenerService.getActiveMediaInfo(applicationContext)
        val fallbackPkg = AnywatchAccessibilityService.lastForegroundPackage
        val activePackage = media?.packageName ?: fallbackPkg ?: "org.chromium.generic"
        val profile = profileRepository.findByAppIdOrPackage(activePackage)

        if (profile?.pause_before_handoff != false) {
            MediaListenerService.pauseActiveMedia(applicationContext)
        }

        overlayManager.showTransitionWave(1800L)

        val resolvedMode = settings.preferredMode.value
        val appId = profile?.app_id ?: activePackage
        val payload = HandoffPayload(
            protocol_version = ProtocolConstants.PROTOCOL_VERSION,
            event_id = UUID.randomUUID().toString(),
            sender_device = settings.toSenderDevice(),
            payload = HandoffInnerPayload(
                app_id = appId,
                mode = resolvedMode,
                timestamp_ms = media?.positionMs ?: 0L,
                metadata = HandoffMetadata(
                    title = media?.title,
                    subtitle = media?.artist,
                    artwork_url = null
                ),
                direct_url = null
            ),
            ttl_seconds = ProtocolConstants.DEFAULT_TTL_SECONDS
        )

        val isTargetTv = target.beacon.device_type == ProtocolConstants.DEVICE_TYPE_ANDROID_TV
        return wakeManager.sendHandoffWithWakeRetry(
            targetIp = target.ipAddress,
            targetPort = target.beacon.http_port,
            targetMac = target.beacon.mac_address,
            payload = payload,
            isTargetTv = isTargetTv
        )
    }

    suspend fun sendGameModeToDevice(target: DiscoveredDevice) {
        gameModeController.requestStreamFromPc(target)
    }

    suspend fun refreshProfilesNow(): Result<Int> = profileRepository.refreshFromRemote()

    private suspend fun executeHandoff(payload: HandoffPayload) {
        overlayManager.showTransitionWave(1800L)

        val inner = payload.payload
        val profile = profileRepository.findByAppIdOrPackage(inner.app_id)
            ?: inner.direct_url?.let { profileRepository.findByUrl(it) }

        val targetPackage = resolveTargetPackage(profile, inner.app_id)

        if (inner.mode == ProtocolConstants.MODE_DIRECT_PARSE && !inner.direct_url.isNullOrBlank()) {
            val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(inner.direct_url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!targetPackage.isNullOrBlank() && isPackageInstalled(targetPackage)) {
                    setPackage(targetPackage)
                }
            }
            runCatching { startActivity(viewIntent) }
                .onFailure { Log.w(TAG, "Direct URL launch failed: ${it.message}") }
            return
        }

        // account_sync fallback or default
        val pkgToLaunch = targetPackage ?: return
        launchAppPackage(pkgToLaunch)

        val syncDelay = profile?.sync_delay_ms ?: 1000L
        delay(syncDelay)

        val steps = profile?.account_sync_steps.orEmpty()
        if (steps.isNotEmpty()) {
            AnywatchAccessibilityService.instance?.executeAccountSyncSteps(pkgToLaunch, steps)
        }
    }

    private fun resolveTargetPackage(profile: AppProfile?, fallbackAppId: String): String? {
        if (profile != null) {
            val preferred = if (settings.isTv) profile.package_tv else profile.package_android
            if (!preferred.isNullOrBlank() && isPackageInstalled(preferred)) return preferred
            val secondary = if (settings.isTv) profile.package_android else profile.package_tv
            if (!secondary.isNullOrBlank() && isPackageInstalled(secondary)) return secondary
        }
        return fallbackAppId.takeIf { isPackageInstalled(it) }
    }

    private fun isPackageInstalled(pkg: String): Boolean {
        return runCatching {
            packageManager.getPackageInfo(pkg, 0)
            true
        }.getOrDefault(false)
    }

    private fun launchAppPackage(pkg: String) {
        val intent = packageManager.getLeanbackLaunchIntentForPackage(pkg)
            ?: packageManager.getLaunchIntentForPackage(pkg)
            ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        runCatching { startActivity(intent) }
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            SERVICE_CHANNEL_ID,
            getString(R.string.notification_channel_service),
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, SERVICE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("LAN Discovery :45454 • HTTP :45455")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                SERVICE_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(SERVICE_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "AnywatchFgService"
        private const val SERVICE_CHANNEL_ID = "anywatch_service"
        private const val SERVICE_NOTIFICATION_ID = 1001

        const val ACTION_OPEN_PICKER = "com.anywatch.action.OPEN_PICKER"
        const val ACTION_REFRESH_DISCOVERY = "com.anywatch.action.REFRESH_DISCOVERY"

        @Volatile
        var activeService: AnywatchForegroundService? = null
            private set

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
        val devices: StateFlow<List<DiscoveredDevice>> = _devices.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, AnywatchForegroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun openDevicePicker(context: Context) {
            val service = activeService
            if (service != null) {
                service.showDevicePickerInternal()
            } else {
                val intent = Intent(context, AnywatchForegroundService::class.java).apply {
                    action = ACTION_OPEN_PICKER
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
