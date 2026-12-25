package org.vpet.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.io.File
import kotlin.concurrent.thread

class PetOverlayService : Service() {

    companion object {
        const val CHANNEL_ID = "vpet_floating_channel"
        const val NOTIFICATION_ID = 4041

        const val ACTION_FEED = "org.vpet.mobile.ACTION_FEED"
        const val ACTION_SLEEP = "org.vpet.mobile.ACTION_SLEEP"
        const val ACTION_CHAT = "org.vpet.mobile.ACTION_CHAT"
        const val ACTION_STOP = "org.vpet.mobile.ACTION_STOP"
        const val ACTION_SET_SCALE = "org.vpet.mobile.ACTION_SET_SCALE"
        const val ACTION_SET_AUTO_WALK = "org.vpet.mobile.ACTION_SET_AUTO_WALK"
        const val ACTION_RELOAD_AI = "org.vpet.mobile.ACTION_RELOAD_AI"

        /** Whether the service exists, so settings are only pushed to a running pet. */
        @Volatile
        var isActive = false
            private set

        /** Called on the main thread when the pet starts or stops. */
        var onActiveChanged: (() -> Unit)? = null

        private fun setActive(active: Boolean) {
            isActive = active
            onActiveChanged?.invoke()
        }
    }

    private var windowManager: WindowManager? = null
    private var petView: PetView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var menu: PetMenu? = null

    private var enginePtr: Long = 0
    private val handler = Handler(Looper.getMainLooper())
    private var isRunning = false
    private var lastFrameTime = 0L
    private var isDraggingPet = false

    private lateinit var prefs: SharedPreferences

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isRunning = false
                    handler.removeCallbacks(tickRunnable)
                    if (enginePtr != 0L) {
                        PetBridge.nativeSave(enginePtr)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (!isRunning && petView != null) {
                        isRunning = true
                        lastFrameTime = SystemClock.uptimeMillis()
                        handler.post(tickRunnable)
                    }
                }
            }
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isRunning || enginePtr == 0L || petView == null) return

            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrameTime > 0) ((now - lastFrameTime) / 1000f).coerceIn(0.01f, 0.1f) else 0.033f
            lastFrameTime = now

            val needsRender = PetBridge.nativeTick(enginePtr, dt)

            // Sync walking, climbing, and falling position from native engine
            if (!isDraggingPet) {
                val newX = PetBridge.nativeGetPosX(enginePtr)
                val pad = petView?.bubblePadPx ?: 0
                val newY = PetBridge.nativeGetPosY(enginePtr) - pad
                layoutParams?.let { params ->
                    if (params.x != newX || params.y != newY) {
                        params.x = newX
                        params.y = newY
                        windowManager?.updateViewLayout(petView, params)
                    }
                }
            }

            if (needsRender) {
                petView?.let { view ->
                    PetBridge.nativeRender(enginePtr, view.renderBitmap)
                    view.invalidate()
                }
            }

            handler.postDelayed(this, 33)
        }
    }

    override fun onCreate() {
        super.onCreate()
        setActive(true)
        prefs = getSharedPreferences("vpet_prefs", Context.MODE_PRIVATE)

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(screenReceiver, filter)

        if (!Settings.canDrawOverlays(this)) {
            // The permission can be revoked while the system restarts this sticky service.
            Toast.makeText(this, R.string.permission_required_title, Toast.LENGTH_LONG).show()
            stopSelf()
        } else if (AssetInstaller.isReady(this)) {
            setupFloatingPet()
        } else {
            installAssetsThenSetup()
        }
    }

    private fun installAssetsThenSetup() {
        thread(name = "vpet-assets") {
            val error = runCatching { AssetInstaller.install(applicationContext) }.exceptionOrNull()
            handler.post {
                if (!isActive) return@post
                if (error == null) {
                    setupFloatingPet()
                } else {
                    android.util.Log.e("VPetMobile", "Failed to extract assets", error)
                    Toast.makeText(this, "Asset setup failed: ${error.message}", Toast.LENGTH_LONG).show()
                    stopSelf()
                }
            }
        }
    }

    private fun setupFloatingPet() {
        val targetPx = prefs.getInt("pet_scale_px", 280).coerceIn(160, 500)
        val bubblePadPx = targetPx / 3

        val contentDir = AssetInstaller.coreDir(this)

        val saveDir = File(filesDir, "saves")
        saveDir.mkdirs()

        val aiBase = prefs.getString("ai_base", "http://10.0.2.2:20128/v1") ?: ""
        val aiKey = ApiKeyStore.get(this)
        val aiModel = prefs.getString("ai_model", "9routerall") ?: ""
        val aiPrompt = prefs.getString("ai_prompt", "") ?: ""
        val aiTimeout = prefs.getInt("ai_timeout", 25)

        enginePtr = PetBridge.nativeInit(
            contentDir.absolutePath,
            saveDir.absolutePath,
            targetPx,
            aiBase,
            aiKey,
            aiModel,
            aiPrompt,
            aiTimeout
        )

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        layoutParams = WindowManager.LayoutParams(
            targetPx,
            targetPx + bubblePadPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("pet_pos_x", 120)
            y = prefs.getInt("pet_pos_y", 350)
            clampToScreen(this, targetPx, bubblePadPx)
        }

        petView = PetView(
            context = this,
            targetPx = targetPx,
            bubblePadPx = bubblePadPx,
            onMoveDelta = { dx, dy ->
                layoutParams?.let { params ->
                    val pad = petView?.bubblePadPx ?: 0
                    params.x += dx
                    params.y += dy
                    clampToScreen(params, petView?.targetPx ?: targetPx, pad)
                    if (enginePtr != 0L) {
                        // The engine works in sprite space: the bubble strip sits above it.
                        PetBridge.nativeSetPos(enginePtr, params.x, params.y + pad)
                    }
                    windowManager?.updateViewLayout(petView, params)
                }
            },
            onDragStart = {
                isDraggingPet = true
                menu?.dismiss()
            },
            onDragEnd = {
                isDraggingPet = false
                layoutParams?.let { params ->
                    if (enginePtr != 0L) {
                        val pad = petView?.bubblePadPx ?: 0
                        PetBridge.nativeSetPos(enginePtr, params.x, params.y + pad)
                        PetBridge.nativeTouch(enginePtr, "drop", 0f, 0f)
                        val snappedX = PetBridge.nativeGetPosX(enginePtr)
                        val snappedY = PetBridge.nativeGetPosY(enginePtr)
                        params.x = snappedX
                        params.y = snappedY - pad
                        windowManager?.updateViewLayout(petView, params)
                    }
                    prefs.edit()
                        .putInt("pet_pos_x", params.x)
                        .putInt("pet_pos_y", params.y)
                        .apply()
                }
            },
            onActionTouch = { type, x, y ->
                if (enginePtr != 0L) {
                    PetBridge.nativeTouch(enginePtr, type, x, y)
                }
            },
            onLongPressAction = {
                showMenu()
            }
        )

        val dm = resources.displayMetrics
        PetBridge.nativeSetScreenBounds(enginePtr, dm.widthPixels, dm.heightPixels)
        layoutParams?.let { PetBridge.nativeSetPos(enginePtr, it.x, it.y + bubblePadPx) }
        val autoWalkPref = prefs.getBoolean("pet_auto_walk", true)
        PetBridge.nativeSetAutoWalk(enginePtr, autoWalkPref)

        windowManager?.addView(petView, layoutParams)
        windowManager?.takeIf { enginePtr != 0L }?.let { wm ->
            layoutParams?.let { params ->
                menu = PetMenu(this, wm, enginePtr, { params }, { stopSelf() })
            }
        }

        isRunning = true
        lastFrameTime = SystemClock.uptimeMillis()
        handler.post(tickRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_FEED -> {
                if (enginePtr != 0L) {
                    PetBridge.nativeFeed(enginePtr, "Snack")
                }
            }
            ACTION_SLEEP -> {
                if (enginePtr != 0L) {
                    PetBridge.nativeToggleSleep(enginePtr)
                }
            }
            ACTION_CHAT -> {
                showMenu()
            }
            ACTION_STOP -> {
                stopSelf()
            }
            ACTION_SET_SCALE -> {
                val newScale = intent.getIntExtra("scale_px", prefs.getInt("pet_scale_px", 280))
                applyScale(newScale)
            }
            ACTION_SET_AUTO_WALK -> {
                if (enginePtr != 0L) {
                    PetBridge.nativeSetAutoWalk(enginePtr, prefs.getBoolean("pet_auto_walk", true))
                }
            }
            ACTION_RELOAD_AI -> {
                applyAiConfig()
            }
        }
        return START_STICKY
    }

    /**
     * Keep the pet reachable, letting its transparent margins leave the screen. Overlay
     * coordinates include the bubble strip of [pad] pixels drawn above the sprite.
     */
    private fun clampToScreen(params: WindowManager.LayoutParams, sprite: Int, pad: Int) {
        val dm = resources.displayMetrics
        val offsetLeft = ((219f * sprite) / 500f).toInt()
        val offsetRight = (((500f - 281f) * sprite) / 500f).toInt()
        val offsetTop = ((150f * sprite) / 500f).toInt()
        val minX = -offsetLeft
        val maxX = (dm.widthPixels - sprite + offsetRight).coerceAtLeast(minX)
        val minY = -offsetTop - pad
        val maxY = (dm.heightPixels - sprite - pad).coerceAtLeast(0)
        params.x = params.x.coerceIn(minX, maxX)
        params.y = params.y.coerceIn(minY, maxY)
    }

    private fun applyScale(newScale: Int) {
        val targetPx = newScale.coerceIn(160, 500)
        val bubblePadPx = targetPx / 3
        prefs.edit().putInt("pet_scale_px", targetPx).apply()
        if (enginePtr != 0L) {
            PetBridge.nativeSetTargetPx(enginePtr, targetPx)
        }
        val oldPad = petView?.bubblePadPx ?: bubblePadPx
        petView?.updateTargetSize(targetPx)
        layoutParams?.let { params ->
            val spriteTop = params.y + oldPad
            params.width = targetPx
            params.height = targetPx + bubblePadPx
            params.y = spriteTop - bubblePadPx
            clampToScreen(params, targetPx, bubblePadPx)
            if (enginePtr != 0L) {
                PetBridge.nativeSetPos(enginePtr, params.x, params.y + bubblePadPx)
            }
            windowManager?.updateViewLayout(petView, params)
        }
    }

    private fun applyAiConfig() {
        val aiBase = prefs.getString("ai_base", "http://10.0.2.2:20128/v1") ?: ""
        val aiKey = ApiKeyStore.get(this)
        val aiModel = prefs.getString("ai_model", "9routerall") ?: ""
        val aiPrompt = prefs.getString("ai_prompt", "") ?: ""
        val aiTimeout = prefs.getInt("ai_timeout", 25)
        if (enginePtr != 0L) {
            PetBridge.nativeUpdateAiConfig(enginePtr, aiBase, aiKey, aiModel, aiPrompt, aiTimeout)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep running as a floating companion even when user closes MainActivity from recents
    }

    private fun showMenu(tab: PetMenu.Tab = PetMenu.Tab.CHAT) {
        menu?.show(tab)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_service_title),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.overlay_service_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val feedIntent = PendingIntent.getService(
            this, 1, Intent(this, PetOverlayService::class.java).apply { action = ACTION_FEED },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val sleepIntent = PendingIntent.getService(
            this, 2, Intent(this, PetOverlayService::class.java).apply { action = ACTION_SLEEP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val chatIntent = PendingIntent.getService(
            this, 3, Intent(this, PetOverlayService::class.java).apply { action = ACTION_CHAT },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 4, Intent(this, PetOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val mainIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.overlay_service_title))
            .setContentText(getString(R.string.overlay_service_desc))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(mainIntent)
            .addAction(0, getString(R.string.action_feed), feedIntent)
            .addAction(0, getString(R.string.action_sleep), sleepIntent)
            .addAction(0, getString(R.string.action_chat), chatIntent)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        menu?.dismiss()
        val dm = resources.displayMetrics
        if (enginePtr != 0L) {
            PetBridge.nativeSetScreenBounds(enginePtr, dm.widthPixels, dm.heightPixels)
            layoutParams?.let { params ->
                val pad = petView?.bubblePadPx ?: 0
                clampToScreen(params, petView?.targetPx ?: 280, pad)
                PetBridge.nativeSetPos(enginePtr, params.x, params.y + pad)
                windowManager?.updateViewLayout(petView, params)
            }
        }
    }

    override fun onDestroy() {
        setActive(false)
        isRunning = false
        handler.removeCallbacks(tickRunnable)

        menu?.dismiss()
        menu = null

        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}

        if (petView != null && windowManager != null) {
            windowManager?.removeView(petView)
            petView?.renderBitmap?.recycle()
            petView = null
        }

        if (enginePtr != 0L) {
            PetBridge.nativeDestroy(enginePtr)
            enginePtr = 0L
        }

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
