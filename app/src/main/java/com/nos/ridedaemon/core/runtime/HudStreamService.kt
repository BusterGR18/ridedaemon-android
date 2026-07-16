package com.nos.ridedaemon.core.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nos.ridedaemon.MainActivity
import com.nos.ridedaemon.R
import com.nos.ridedaemon.core.hud.HudConnectionState
import com.nos.ridedaemon.core.hud.HudLogLevel

/**
 * Owns the long-lived MotoPlay stream while the UI is backgrounded or the
 * device screen is locked.
 */
class HudStreamService : Service() {
    private val controller by lazy { HudRuntime.controller(applicationContext) }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var startedForStreaming = false

    private val notificationUpdater = object : Runnable {
        override fun run() {
            if (!startedForStreaming) return

            val snapshot = controller.diagnostics.snapshot.value
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification(snapshot.state.name))

            if (snapshot.state == HudConnectionState.IDLE || snapshot.state == HudConnectionState.ERROR) {
                stopServiceRuntime(stopController = false)
                return
            }

            mainHandler.postDelayed(this, NOTIFICATION_UPDATE_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startStreamRuntime()
            ACTION_STOP -> stopServiceRuntime(stopController = true)
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep streaming when the activity task is dismissed. The explicit
        // Stop action/notification remains the authoritative shutdown path.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(notificationUpdater)
        try {
            controller.stop()
        } catch (error: Exception) {
            Log.w(TAG, "Controller stop during service destruction failed", error)
        }
        releaseLocks()
        super.onDestroy()
    }

    private fun startStreamRuntime() {
        if (startedForStreaming) return
        startedForStreaming = true

        startForeground(NOTIFICATION_ID, buildNotification("STARTING"))
        acquireLocks()
        controller.diagnostics.log(
            HudLogLevel.INFO,
            "SERVICE",
            "Foreground service active; CPU and high-performance Wi-Fi locks acquired"
        )
        mainHandler.removeCallbacks(notificationUpdater)
        mainHandler.post(notificationUpdater)

        val state = controller.diagnostics.snapshot.value.state
        if (state !in setOf(HudConnectionState.IDLE, HudConnectionState.ERROR)) return

        try {
            controller.start()
        } catch (error: Exception) {
            Log.e(TAG, "Unable to start HUD stream", error)
            controller.diagnostics.recordError(
                "Foreground service failed to start stream: ${error.message}",
                fatal = true
            )
            stopServiceRuntime(stopController = false)
        }
    }

    private fun stopServiceRuntime(stopController: Boolean) {
        if (!startedForStreaming && !stopController) return
        startedForStreaming = false
        mainHandler.removeCallbacks(notificationUpdater)

        if (stopController) {
            try {
                controller.stop()
            } catch (error: Exception) {
                Log.w(TAG, "Unable to stop HUD controller", error)
            }
        }

        releaseLocks()
        controller.diagnostics.log(
            HudLogLevel.INFO,
            "SERVICE",
            "Foreground service stopping; CPU and Wi-Fi locks released"
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wakeLock?.isHeld != true) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "$packageName:HudStreamCpu"
            ).apply {
                setReferenceCounted(false)
                acquire()
            }
        }

        if (wifiLock?.isHeld != true) {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wifiManager.createWifiLock(
                WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                "$packageName:HudStreamWifi"
            ).apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "MotoPlay stream",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the CFMOTO HUD stream active in the background"
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(state: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, HudStreamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("CFMOTO HUD stream")
            .setContentText("State: $state · 800×400 @ 30 fps")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    companion object {
        private const val TAG = "HudStreamService"
        private const val CHANNEL_ID = "hud_stream"
        private const val NOTIFICATION_ID = 10920
        private const val NOTIFICATION_UPDATE_MS = 1_000L

        const val ACTION_START = "com.nos.ridedaemon.action.START_HUD_STREAM"
        const val ACTION_STOP = "com.nos.ridedaemon.action.STOP_HUD_STREAM"

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, HudStreamService::class.java).setAction(ACTION_START)
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, HudStreamService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}
