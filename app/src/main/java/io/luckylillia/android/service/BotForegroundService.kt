package io.luckylillia.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.luckylillia.android.LuckyLilliaApp
import io.luckylillia.android.MainActivity
import io.luckylillia.android.R
import io.luckylillia.android.runtime.BotStatus
import io.luckylillia.android.runtime.RuntimeSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class BotForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val app: LuckyLilliaApp
        get() = application as LuckyLilliaApp

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel(this)

        serviceScope.launch {
            app.processManager.state.collectLatest { snapshot ->
                updateNotification(snapshot)
                syncLocks(snapshot)
            }
        }

        serviceScope.launch {
            app.settings.state.collectLatest {
                syncLocks(app.processManager.state.value)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must enter foreground immediately to satisfy Android 12+/14+/15+ FGS start deadline.
        promoteForeground(app.processManager.state.value)

        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    app.processManager.stop()
                    releaseLocks()
                    ServiceCompat.stopForeground(this@BotForegroundService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            ACTION_RESTART -> {
                serviceScope.launch {
                    app.processManager.restart()
                }
            }

            ACTION_START, null -> {
                serviceScope.launch {
                    app.processManager.start()
                }
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun promoteForeground(snapshot: RuntimeSnapshot) {
        val notification = buildNotification(snapshot)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun updateNotification(snapshot: RuntimeSnapshot) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(snapshot))
    }

    private fun buildNotification(snapshot: RuntimeSnapshot): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val restartPi = PendingIntent.getService(
            this,
            1,
            Intent(this, BotForegroundService::class.java).setAction(ACTION_RESTART),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopPi = PendingIntent.getService(
            this,
            2,
            Intent(this, BotForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = when (snapshot.status) {
            BotStatus.EXTRACTING -> "幸运莉莉娅 · 正在解压"
            BotStatus.STARTING -> "幸运莉莉娅 · 正在启动"
            BotStatus.RUNNING -> "幸运莉莉娅 · 运行中"
            BotStatus.STOPPING -> "幸运莉莉娅 · 正在停止"
            BotStatus.STOPPED -> "幸运莉莉娅 · 已停止"
            BotStatus.ERROR -> "幸运莉莉娅 · 运行异常"
        }

        val text = when (snapshot.status) {
            BotStatus.RUNNING -> "WebUI: ${snapshot.localWebUiUrl}"
            BotStatus.ERROR -> snapshot.errorMessage ?: snapshot.statusMessage
            else -> snapshot.statusMessage
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_llbot)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openPi)
            .setOngoing(snapshot.isActive)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "打开", openPi)
            .addAction(0, "重启", restartPi)
            .addAction(0, "停止", stopPi)
            .build()
    }

    private fun syncLocks(snapshot: RuntimeSnapshot) {
        val shouldHold = snapshot.isActive && app.settings.current.keepAliveWakeLock
        if (shouldHold) {
            acquireLocks()
        } else {
            releaseLocks()
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(PowerManager::class.java)
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LuckyLillia:BotWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire()
            }
        }

        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(WifiManager::class.java)
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "LuckyLillia:BotWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }

    companion object {
        const val CHANNEL_ID = "llbot_runtime_service"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "io.luckylillia.android.action.START"
        const val ACTION_STOP = "io.luckylillia.android.action.STOP"
        const val ACTION_RESTART = "io.luckylillia.android.action.RESTART"

        fun ensureNotificationChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        fun startBot(context: Context) {
            val intent = Intent(context, BotForegroundService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun restartBot(context: Context) {
            val intent = Intent(context, BotForegroundService::class.java).setAction(ACTION_RESTART)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopBot(context: Context) {
            val intent = Intent(context, BotForegroundService::class.java).setAction(ACTION_STOP)
            // Use startService when stopping if service is running; fallback safely if not running
            runCatching {
                context.startService(intent)
            }.onFailure {
                val app = context.applicationContext as? LuckyLilliaApp ?: return
                CoroutineScope(Dispatchers.IO).launch { app.processManager.stop() }
            }
        }
    }
}
