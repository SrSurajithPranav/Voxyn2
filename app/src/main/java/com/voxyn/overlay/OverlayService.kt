package com.voxyn.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.pm.ServiceInfo
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import com.voxyn.MainActivity
import com.voxyn.engine.VoxynEngine
import com.voxyn.pet.PetPreferencesRepository
import com.voxyn.pet.PetSoundManager
import com.voxyn.pet.PetStateBridge
import com.voxyn.utils.VoxynLogger
import org.koin.android.ext.android.inject

class OverlayService : Service() {

    private val surfaceStore: IslandSurfaceStore by inject()
    private val todoRepository: IslandTodoRepository by inject()
    private val mediaRepository: IslandMediaRepository by inject()
    private val activityRepository: IslandActivityRepository by inject()
    private val petStateBridge: PetStateBridge by inject()
    private val petPreferencesRepository: PetPreferencesRepository by inject()
    private val petSoundManager: PetSoundManager by inject()
    private val engine: VoxynEngine by inject()
    private var batteryReceiver: BroadcastReceiver? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    companion object {
        const val CHANNEL_ID = "voxyn_overlay"
        const val NOTIF_ID   = 3003

        // Singleton so VoxynEngine can call setState directly without startService overhead
        var instance: OverlayService? = null
            private set
    }

    private var wm: WindowManager? = null
    private var dynamicIsland: DynamicIsland? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private val handler = Handler(Looper.getMainLooper())

    // Queue state changes that arrive before the island is ready
    private var pendingState: Pair<IslandState, String?>? = null
    private var islandReady = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, buildNotification())
        }
        VoxynLogger.i("OverlayService created", "OVERLAY")
        registerDeviceEvents()

        // Post island creation to main thread to ensure it runs after startForeground
        handler.post {
            if (android.provider.Settings.canDrawOverlays(this)) {
                showDynamicIsland()
            } else {
                VoxynLogger.w("Overlay permission not granted — DynamicIsland won't show", "OVERLAY")
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val stateStr = intent?.getStringExtra("state") ?: return START_STICKY
        val textStr  = intent.getStringExtra("text")
        val state = islandStateFromPipeline(stateStr)
        if (state == null) {
            VoxynLogger.w("Ignoring unknown island state event: $stateStr", "OVERLAY")
            return START_STICKY
        }
        surfaceStore.setVoiceState(state, textStr)

        // If island isn't ready yet, save the state and apply it once ready
        if (!islandReady) {
            pendingState = Pair(state, textStr)
            VoxynLogger.d("Island not ready yet, queuing state: $stateStr", "OVERLAY")
        } else {
            handler.post { dynamicIsland?.renderState(surfaceStore.state.value) }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        unregisterDeviceEvents()
        removeDynamicIsland()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val windowManager = wm ?: return
        val metrics = resolveCutoutMetrics(windowManager)
        dynamicIsland?.onConfigurationUpdated(
            metrics = metrics,
            isLandscape = newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        )
    }

    // ─── Island creation ──────────────────────────────────────────────

    private fun showDynamicIsland() {
        if (!android.provider.Settings.canDrawOverlays(this)) {
            VoxynLogger.w("Cannot draw overlays — skipping DynamicIsland creation", "OVERLAY")
            return
        }
        try {
            removeDynamicIsland()
            wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            val windowManager = wm ?: return
            val density = resources.displayMetrics.density
            val cutoutMetrics = resolveCutoutMetrics(windowManager)
            val heightPx = computeCompactHeightPx(cutoutMetrics, density)
            val initialWidthPx = if (cutoutMetrics.hasTopCenterCutout) {
                (176f * density).toInt()
            } else {
                (148f * density).toInt()
            }
            val notchY = DynamicIslandPhysics.computeNotchAnchorY(cutoutMetrics, heightPx, density)

            layoutParams = WindowManager.LayoutParams(
                initialWidthPx,
                heightPx,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = cutoutMetrics.cutoutCenterOffsetXPx
                y = notchY
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            val island = DynamicIsland(
                this,
                windowManager,
                layoutParams!!,
                cutoutMetrics,
                surfaceStore,
                todoRepository,
                mediaRepository,
                activityRepository,
                petStateBridge,
                petPreferencesRepository,
                petSoundManager
            ) { command ->
                when (command) {
                    "__APPROVE__" -> engine.resolvePendingApproval(approved = true)
                    "__REJECT__" -> engine.resolvePendingApproval(approved = false)
                    else -> {
                        if (!engine.isProcessing()) engine.process(command)
                        else VoxynLogger.w("Island shortcut ignored while the voice pipeline is busy", "OVERLAY")
                    }
                }
            }
            dynamicIsland = island

            windowManager.addView(island, layoutParams)
            islandReady = true
            val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            island.onConfigurationUpdated(cutoutMetrics, isLandscape)
            VoxynLogger.i(
                "DynamicIsland added (${initialWidthPx}x${heightPx}px @ x=${layoutParams!!.x}, y=$notchY, cutout=${cutoutMetrics.hasTopCenterCutout})",
                "OVERLAY"
            )

            // Apply any state that arrived before we were ready
            pendingState?.let {
                pendingState = null
                handler.postDelayed({ dynamicIsland?.renderState(surfaceStore.state.value) }, 80L)
            }

        } catch (e: Exception) {
            VoxynLogger.e("Failed to add DynamicIsland: ${e.message}", tag = "OVERLAY")
            dynamicIsland = null
            islandReady = false
        }
    }

    private fun computeCompactHeightPx(metrics: CutoutMetrics, density: Float): Int {
        val cutoutH = (metrics.cutoutBottomPx - metrics.cutoutTopPx).coerceAtLeast(0)
        val minH = (32f * density).toInt()
        val maxH = (38f * density).toInt()
        return if (metrics.hasTopCenterCutout && cutoutH > 0) {
            (cutoutH + (6f * density).toInt()).coerceIn(minH, maxH)
        } else {
            (34f * density).toInt()
        }
    }

    private fun resolveCutoutMetrics(windowManager: WindowManager): CutoutMetrics {
        val density = resources.displayMetrics.density
        val statusBarId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val fallbackStatusH = if (statusBarId > 0) resources.getDimensionPixelSize(statusBarId) else (32f * density).toInt()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val screenW = bounds.width().coerceAtLeast(resources.displayMetrics.widthPixels)
            val insets = metrics.windowInsets
            val statusTop = insets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top
                .takeIf { it > 0 } ?: fallbackStatusH
            val cutout = insets.displayCutout
            if (cutout != null && cutout.boundingRects.isNotEmpty()) {
                val topRect = cutout.boundingRects.firstOrNull { rect ->
                    rect.top < statusTop && rect.width() > 0 && rect.height() > 0
                }
                if (topRect != null) {
                    val offsetFromCenter = topRect.centerX() - screenW / 2
                    val isTopCenter = kotlin.math.abs(offsetFromCenter) < (screenW * 0.22f)
                    return CutoutMetrics(
                        statusBarHeightPx = statusTop,
                        cutoutTopPx = topRect.top,
                        cutoutBottomPx = topRect.bottom,
                        cutoutWidthPx = topRect.width(),
                        cutoutCenterOffsetXPx = if (isTopCenter) offsetFromCenter else 0,
                        hasTopCenterCutout = isTopCenter
                    )
                }
            }
            return CutoutMetrics(
                statusBarHeightPx = statusTop,
                cutoutTopPx = 0,
                cutoutBottomPx = 0,
                cutoutWidthPx = 0,
                cutoutCenterOffsetXPx = 0,
                hasTopCenterCutout = false
            )
        }

        return CutoutMetrics(
            statusBarHeightPx = fallbackStatusH,
            cutoutTopPx = 0,
            cutoutBottomPx = 0,
            cutoutWidthPx = 0,
            cutoutCenterOffsetXPx = 0,
            hasTopCenterCutout = false
        )
    }

    private fun removeDynamicIsland() {
        try {
            val island = dynamicIsland
            if (island != null) {
                wm?.removeView(island)
            }
        } catch (_: Exception) {}
        dynamicIsland = null
        islandReady = false
    }

    // ─── State ────────────────────────────────────────────────────────

    fun setState(stateStr: String, textStr: String? = null) {
        val state = islandStateFromPipeline(stateStr)
        if (state == null) {
            VoxynLogger.w("Ignoring unknown island state event: $stateStr", "OVERLAY")
            return
        }
        surfaceStore.setVoiceState(state, textStr)
        if (!islandReady) {
            pendingState = Pair(state, textStr)
            return
        }
        handler.post { dynamicIsland?.renderState(surfaceStore.state.value) }
    }

    private fun registerDeviceEvents() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        batteryReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = battery?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = battery?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1) ?: -1
                val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
                val plugged = battery?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0
                surfaceStore.setBattery(percent, plugged != 0)
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(batteryReceiver, filter)
            }
            batteryReceiver?.onReceive(this, null)
        } catch (e: Exception) {
            VoxynLogger.w("Battery status unavailable: ${e.message}", "OVERLAY")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val callback = object : AudioDeviceCallback() {
                    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = updateHeadphones(audioManager)
                    override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = updateHeadphones(audioManager)
                }
                audioDeviceCallback = callback
                audioManager.registerAudioDeviceCallback(callback, handler)
                updateHeadphones(audioManager)
            } catch (e: Exception) {
                VoxynLogger.w("Headphone status unavailable: ${e.message}", "OVERLAY")
                surfaceStore.setHeadphonesConnected(false, available = false)
            }
        }
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching
            val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            val initialOnline = activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            petStateBridge.setNetworkAvailable(initialOnline)
            val netCb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    petStateBridge.setNetworkAvailable(true)
                }

                override fun onLost(network: Network) {
                    val stillOnline = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                    petStateBridge.setNetworkAvailable(stillOnline)
                }
            }
            cm.registerDefaultNetworkCallback(netCb)
            networkCallback = netCb
        }.onFailure {
            VoxynLogger.w("Network callback registration skipped: ${it.message}", "OVERLAY")
        }
    }

    private fun updateHeadphones(audioManager: AudioManager) {
        try {
            val headphoneTypes = setOf(
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET
            )
            surfaceStore.setHeadphonesConnected(audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in headphoneTypes })
        } catch (e: SecurityException) {
            surfaceStore.setHeadphonesConnected(false, available = false)
            VoxynLogger.w("Headphone status requires device access: ${e.message}", "OVERLAY")
        }
    }

    private fun unregisterDeviceEvents() {
        batteryReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        batteryReceiver = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            audioDeviceCallback?.let {
                try { (getSystemService(Context.AUDIO_SERVICE) as AudioManager).unregisterAudioDeviceCallback(it) } catch (_: Exception) {}
            }
        }
        audioDeviceCallback = null
        networkCallback?.let { cb ->
            runCatching {
                (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.unregisterNetworkCallback(cb)
            }
        }
        networkCallback = null
    }

    fun setMicrophoneLevel(rmsDb: Float) {
        val normalized = ((rmsDb + 55f) / 40f).coerceIn(0f, 1f)
        petStateBridge.setAudioLevel(normalized)
        handler.post { dynamicIsland?.updateAudioLevel(rmsDb) }
    }

    fun setSpeechActive(active: Boolean) {
        petStateBridge.setSpeakingActive(active)
        handler.post { dynamicIsland?.setSpeechActive(active) }
    }

    // ─── Notification ─────────────────────────────────────────────────

    private fun buildNotification(): Notification {
        val openPi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("VOXYN Dynamic Island")
            .setContentText("Active")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openPi)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "VOXYN Dynamic Island", NotificationManager.IMPORTANCE_MIN)
                        .apply { setShowBadge(false) }
                )
        }
    }
}
