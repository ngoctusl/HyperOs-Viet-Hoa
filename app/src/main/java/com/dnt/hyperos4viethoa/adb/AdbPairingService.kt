package com.dnt.hyperos4viethoa.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.dnt.hyperos4viethoa.MainActivity
import com.dnt.hyperos4viethoa.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AdbPairingService : Service() {

    companion object {
        const val CHANNEL_ID = "dnt_adb_pairing_channel"
        const val NOTIF_ID = 4040
        const val ACTION_START = "com.dnt.hyperos4viethoa.action.START_PAIRING"
        const val ACTION_REPLY = "com.dnt.hyperos4viethoa.action.REPLY_PAIRING_CODE"
        const val ACTION_STOP = "com.dnt.hyperos4viethoa.action.STOP_PAIRING"
        const val KEY_PAIRING_CODE = "key_pairing_code"
        private const val SERVICE_TYPE = "_adb-tls-pairing._tcp"

        @Volatile
        var discoveredHost: String = "127.0.0.1"
            private set

        @Volatile
        var discoveredPort: Int = -1
            private set

        fun start(context: Context) {
            val intent = Intent(context, AdbPairingService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AdbPairingService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var nsdManager: NsdManager? = null
    private var discoveryStarted = false

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) {}
        override fun onServiceFound(service: NsdServiceInfo) {
            if (service.serviceType.contains("adb-tls-pairing")) {
                try {
                    nsdManager?.resolveService(service, resolveListener)
                } catch (_: Exception) {
                }
            }
        }
        override fun onServiceLost(service: NsdServiceInfo) {}
        override fun onDiscoveryStopped(serviceType: String) {}
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            discoveryStarted = false
        }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            discoveryStarted = false
        }
    }

    private val resolveListener = object : NsdManager.ResolveListener {
        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
            val host = serviceInfo.host?.hostAddress ?: "127.0.0.1"
            val port = serviceInfo.port
            if (port > 0) {
                discoveredHost = host
                discoveredPort = port
                updateNotification(buildReplyNotification("Đã tìm thấy cổng ghép nối ($port)! Nhập mã 6 số ngay tại đây:"))
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopDiscovery()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_REPLY -> {
                val input = RemoteInput.getResultsFromIntent(intent)
                val code = input?.getCharSequence(KEY_PAIRING_CODE)?.toString()?.trim().orEmpty()
                if (code.length == 6 && discoveredPort > 0) {
                    updateNotification(buildInfoNotification("Đang ghép nối & tự động Việt hoá HyperOS 4..."))
                    handlePairingAndAutoLocalize(discoveredHost, discoveredPort, code)
                } else {
                    updateNotification(buildReplyNotification("Mã cần đúng 6 số. Vui lòng nhập lại:"))
                }
            }
            else -> {
                startForeground(NOTIF_ID, buildInfoNotification("Đang tìm dịch vụ ghép nối... Mở Gỡ lỗi không dây > Ghép nối bằng mã 6 số."))
                startDiscovery()
            }
        }
        return START_NOT_STICKY
    }

    private fun handlePairingAndAutoLocalize(host: String, port: Int, code: String) {
        scope.launch {
            val pairRes = LocalAdbManager.pair(this@AdbPairingService, host, port, code)
            if (pairRes.isFailure) {
                updateNotification(buildReplyNotification("Ghép nối thất bại: ${pairRes.exceptionOrNull()?.message}. Nhập mã 6 số mới:"))
                return@launch
            }
            updateNotification(buildInfoNotification("Ghép nối thành công! Đang tự động kết nối & ép vi-VN..."))
            val connRes = LocalAdbManager.autoConnect(this@AdbPairingService, 10000L)
            if (connRes.isFailure) {
                updateNotification(buildInfoNotification("Đã ghép nối! Hãy mở lại app để hoàn tất kết nối."))
                stopDiscovery()
                return@launch
            }
            val autoRes = LocalAdbManager.runFullAutoLocalization(this@AdbPairingService)
            if (autoRes.isSuccess) {
                updateNotification(buildInfoNotification("Hoàn tất! Đã ép Tiếng Việt (vi-VN) & bật Lớp phủ HyperOS 4."))
            } else {
                updateNotification(buildInfoNotification("Đã kết nối ADB nội bộ! Mở app để bấm Việt hoá 1 chạm."))
            }
            stopDiscovery()
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun startDiscovery() {
        if (discoveryStarted) return
        try {
            nsdManager?.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            discoveryStarted = true
        } catch (_: Exception) {
        }
    }

    private fun stopDiscovery() {
        if (!discoveryStarted) return
        try {
            nsdManager?.stopServiceDiscovery(discoveryListener)
        } catch (_: Exception) {
        }
        discoveryStarted = false
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Ghép nối Gỡ lỗi không dây",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildInfoNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_translate_tile)
            .setContentTitle("HyperOS 4 Việt Hoá (Không cần Shizuku)")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
    }

    private fun buildReplyNotification(prompt: String): Notification {
        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel("Nhập mã 6 số")
            .build()

        val replyIntent = Intent(this, AdbPairingService::class.java).apply {
            action = ACTION_REPLY
        }
        val replyPending = PendingIntent.getService(
            this,
            1,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val action = NotificationCompat.Action.Builder(
            R.drawable.ic_translate_tile,
            "Nhập mã ghép nối",
            replyPending
        )
            .addRemoteInput(remoteInput)
            .build()

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_translate_tile)
            .setContentTitle("Tìm thấy Gỡ lỗi không dây!")
            .setContentText(prompt)
            .setStyle(NotificationCompat.BigTextStyle().bigText(prompt))
            .addAction(action)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
    }

    private fun updateNotification(notif: Notification) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, notif)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopDiscovery()
        scope.cancel()
        super.onDestroy()
    }
}
