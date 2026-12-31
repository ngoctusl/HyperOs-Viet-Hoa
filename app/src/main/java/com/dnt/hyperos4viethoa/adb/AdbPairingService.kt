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
import android.net.wifi.WifiManager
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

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

        private val portListeners = CopyOnWriteArrayList<(String, Int) -> Unit>()

        fun addPortListener(listener: (String, Int) -> Unit) {
            portListeners.add(listener)
            if (discoveredPort > 0) {
                listener(discoveredHost, discoveredPort)
            }
        }

        fun removePortListener(listener: (String, Int) -> Unit) {
            portListeners.remove(listener)
        }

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
    private val nsdExecutor = Executors.newSingleThreadExecutor()
    private var nsdManager: NsdManager? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var discoveryStarted = false
    private val activeInfoCallbacks = ArrayList<Any>()

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) {}
        override fun onServiceFound(service: NsdServiceInfo) {
            if (service.serviceType.contains("adb-tls-pairing")) {
                resolveDiscoveredService(service)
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

    private fun resolveDiscoveredService(service: NsdServiceInfo) {
        val mgr = nsdManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val cb = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                    override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                        val port = serviceInfo.port
                        val host = serviceInfo.hostAddresses.firstOrNull()?.hostAddress ?: "127.0.0.1"
                        if (port > 0) {
                            onPortFound(host, port)
                        }
                    }
                    override fun onServiceLost() {}
                    override fun onServiceInfoCallbackUnregistered() {}
                }
                activeInfoCallbacks.add(cb)
                mgr.registerServiceInfoCallback(service, nsdExecutor, cb)
            } catch (_: Throwable) {
            }
        } else {
            @Suppress("DEPRECATION")
            try {
                mgr.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val port = serviceInfo.port
                        val host = serviceInfo.host?.hostAddress ?: "127.0.0.1"
                        if (port > 0) {
                            onPortFound(host, port)
                        }
                    }
                })
            } catch (_: Throwable) {
            }
        }
    }

    private fun onPortFound(host: String, port: Int) {
        discoveredHost = host
        discoveredPort = port
        portListeners.forEach {
            try {
                it(host, port)
            } catch (_: Throwable) {
            }
        }
        updateNotification(
            buildReplyNotification("Đã thấy cổng ghép nối ($port)! Bấm 'Nhập mã 6 số' bên dưới:")
        )
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wm.createMulticastLock("dnt_hyperos_adb_mdns").apply {
                setReferenceCounted(false)
            }
        } catch (_: Throwable) {
        }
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
                val raw = input?.getCharSequence(KEY_PAIRING_CODE)?.toString()?.trim().orEmpty()
                val digits = raw.filter { it.isDigit() }
                if (digits.length == 6) {
                    updateNotification(buildInfoNotification("Đang ghép nối & tự động Việt hoá HyperOS 4..."))
                    handlePairingAndAutoLocalize(digits)
                } else {
                    updateNotification(buildReplyNotification("Mã cần đúng 6 chữ số (vừa nhập: $raw). Nhập lại:"))
                }
            }
            else -> {
                // Always attach the Reply action immediately so user can enter code right away
                val initialMsg = if (discoveredPort > 0) {
                    "Đã thấy cổng ($discoveredPort)! Bấm 'Nhập mã 6 số' bên dưới:"
                } else {
                    "Mở Gỡ lỗi không dây → Ghép nối bằng mã → bấm 'Nhập mã 6 số' ở thông báo này."
                }
                startForeground(NOTIF_ID, buildReplyNotification(initialMsg))
                startDiscovery()
            }
        }
        return START_NOT_STICKY
    }

    private fun handlePairingAndAutoLocalize(code: String) {
        scope.launch {
            var waited = 0
            while (discoveredPort <= 0 && waited < 3000) {
                delay(200)
                waited += 200
            }
            if (discoveredPort <= 0) {
                updateNotification(
                    buildReplyNotification("Chưa dò thấy cổng ghép nối. Hãy giữ màn hình mã 6 số đang mở hoặc dùng 'Nhập mã 6 số' trong app:")
                )
                return@launch
            }
            val pairRes = LocalAdbManager.pair(this@AdbPairingService, discoveredHost, discoveredPort, code)
            if (pairRes.isFailure) {
                updateNotification(
                    buildReplyNotification("Ghép nối thất bại (${pairRes.exceptionOrNull()?.message}). Nhập mã 6 số mới:")
                )
                return@launch
            }
            updateNotification(buildInfoNotification("Ghép nối thành công! Đang tự động kết nối & ép Tiếng Việt vi-VN..."))
            val connRes = LocalAdbManager.autoConnect(this@AdbPairingService, 10000L)
            if (connRes.isFailure) {
                updateNotification(buildInfoNotification("Đã ghép nối! Mở lại app và bấm nút Tự động để hoàn tất."))
                stopDiscovery()
                return@launch
            }
            val autoRes = LocalAdbManager.runFullAutoLocalization(this@AdbPairingService)
            if (autoRes.isSuccess) {
                updateNotification(buildInfoNotification("Hoàn tất! Đã ép Tiếng Việt (vi-VN) & bật Lớp phủ HyperOS 4."))
            } else {
                updateNotification(buildInfoNotification("Đã kết nối ADB nội bộ! Mở app bấm Việt hoá 1 chạm."))
            }
            stopDiscovery()
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun startDiscovery() {
        if (discoveryStarted) return
        try {
            multicastLock?.acquire()
        } catch (_: Throwable) {
        }
        try {
            nsdManager?.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            discoveryStarted = true
        } catch (_: Throwable) {
        }
    }

    private fun stopDiscovery() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val mgr = nsdManager
            activeInfoCallbacks.forEach { cb ->
                try {
                    mgr?.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)
                } catch (_: Throwable) {
                }
            }
            activeInfoCallbacks.clear()
        }
        if (discoveryStarted) {
            try {
                nsdManager?.stopServiceDiscovery(discoveryListener)
            } catch (_: Throwable) {
            }
            discoveryStarted = false
        }
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Throwable) {
        }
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
            .setContentTitle("HyperOS 4 Việt Hoá")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
    }

    private fun buildReplyNotification(prompt: String): Notification {
        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel("Gõ mã 6 số tại đây")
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
            "Nhập mã 6 số",
            replyPending
        )
            .addRemoteInput(remoteInput)
            .build()

        val openIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java).apply {
                putExtra("open_manual_pairing", true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_translate_tile)
            .setContentTitle("Ghép nối Gỡ lỗi không dây")
            .setContentText(prompt)
            .setStyle(NotificationCompat.BigTextStyle().bigText(prompt))
            .setContentIntent(openIntent)
            .addAction(action)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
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
        nsdExecutor.shutdownNow()
        scope.cancel()
        super.onDestroy()
    }
}
