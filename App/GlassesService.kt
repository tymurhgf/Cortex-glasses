package com.cortex.glasses

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat

class GlassesService : Service() {
    private var server: MiniHttpServer? = null
    private var tts: TtsEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        startServer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun startServer() {
        if (server != null) return
        val engine = TtsEngine(this)
        tts = engine
        val api = GlassesApi(this, engine)
        val srv = MiniHttpServer(BuildConfig.SERVER_PORT) { api.handle(it) }
        try {
            srv.start()
            server = srv
            ServerState.running.value = true
            ServerState.serverError.value = null
            ServerState.log("Сервер запущено на порту ${BuildConfig.SERVER_PORT}")
        } catch (e: Exception) {
            Log.e("CortexService", "server start failed", e)
            ServerState.serverError.value = "Не вдалося запустити сервер: ${e.message}"
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cortex:server").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    override fun onDestroy() {
        server?.stop(); server = null
        tts?.shutdown(); tts = null
        wakeLock?.let { if (it.isHeld) it.release() }
        ServerState.running.value = false
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Окуляри Cortex", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_cortex)
            .setContentTitle("Cortex працює")
            .setContentText("Окуляри можуть підключатися до точки доступу «${BuildConfig.HOTSPOT_SSID}»")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "cortex_service"
        private const val NOTIF_ID = 1
        const val ACTION_STOP = "com.cortex.glasses.STOP"

        fun start(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, GlassesService::class.java))
            } catch (e: Exception) {
                Log.e("CortexService", "start failed", e)
            }
        }
    }
}
