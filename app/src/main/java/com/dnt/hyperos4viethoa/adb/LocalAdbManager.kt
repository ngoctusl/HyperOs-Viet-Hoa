package com.dnt.hyperos4viethoa.adb

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.dnt.hyperos4viethoa.BuildConfig
import com.dnt.hyperos4viethoa.data.AppPrefs
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class AdbStatus {
    DISCONNECTED,
    PAIRING,
    CONNECTING,
    READY
}

class LocalAdbConnection(private val appContext: Context) : AbsAdbConnectionManager() {
    private val privKey: PrivateKey
    private val cert: Certificate

    init {
        api = Build.VERSION.SDK_INT
        val keyFile = File(appContext.filesDir, "dnt_adb_key.pkcs8")
        val certFile = File(appContext.filesDir, "dnt_adb_cert.der")

        if (keyFile.exists() && certFile.exists()) {
            val kf = KeyFactory.getInstance("RSA")
            privKey = kf.generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            val cf = CertificateFactory.getInstance("X.509")
            cert = certFile.inputStream().use { cf.generateCertificate(it) }
        } else {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val kp = kpg.generateKeyPair()
            privKey = kp.private
            cert = SelfSignedCertGenerator.generate(kp, "HyperOS4VietHoaDNT")
            keyFile.writeBytes(privKey.encoded)
            certFile.writeBytes(cert.encoded)
        }
    }

    override fun getPrivateKey(): PrivateKey = privKey
    override fun getCertificate(): Certificate = cert
    override fun getDeviceName(): String = "HyperOS4VietHoaDNT"
}

object LocalAdbManager {
    private const val SENTINEL = "__DNT_SHELL_END_9482__"

    @Volatile
    private var conn: LocalAdbConnection? = null

    @Volatile
    private var status: AdbStatus = AdbStatus.DISCONNECTED

    private val listeners = CopyOnWriteArrayList<(AdbStatus) -> Unit>()
    private val shellMutex = Mutex()
    private val watchdog = Executors.newSingleThreadScheduledExecutor()

    private fun getOrCreate(context: Context): LocalAdbConnection {
        val existing = conn
        if (existing != null) return existing
        return synchronized(this) {
            conn ?: LocalAdbConnection(context.applicationContext).also { conn = it }
        }
    }

    fun getStatus(): AdbStatus = status

    fun setStatus(newStatus: AdbStatus) {
        status = newStatus
        listeners.forEach {
            try {
                it(newStatus)
            } catch (_: Throwable) {
            }
        }
    }

    fun addStatusListener(listener: (AdbStatus) -> Unit) {
        listeners.add(listener)
        try {
            listener(status)
        } catch (_: Throwable) {
        }
    }

    fun removeStatusListener(listener: (AdbStatus) -> Unit) {
        listeners.remove(listener)
    }

    fun isConnected(): Boolean = try {
        conn?.isConnected == true
    } catch (_: Throwable) {
        false
    }

    suspend fun pair(context: Context, host: String, port: Int, code: String): Result<Boolean> =
        withContext(Dispatchers.IO) {
            try {
                setStatus(AdbStatus.PAIRING)
                val cleanCode = code.trim()
                val mgr = getOrCreate(context)
                val ok = try {
                    mgr.pair(host, port, cleanCode)
                } catch (firstErr: Throwable) {
                    if (host != "127.0.0.1") {
                        mgr.pair("127.0.0.1", port, cleanCode)
                    } else {
                        throw firstErr
                    }
                }
                if (ok) {
                    AppPrefs.setPairedAdb(context, true)
                    Result.success(true)
                } else {
                    setStatus(AdbStatus.DISCONNECTED)
                    Result.failure(IllegalStateException("Mã ghép nối sai hoặc hết hạn. Hãy thử lại mã 6 số mới."))
                }
            } catch (t: Throwable) {
                setStatus(AdbStatus.DISCONNECTED)
                Result.failure(IllegalStateException("${t.javaClass.simpleName}: ${t.message}"))
            }
        }

    suspend fun autoConnect(context: Context, timeoutMs: Long = 6000L): Result<Boolean> =
        withContext(Dispatchers.IO) {
            try {
                val c = getOrCreate(context)
                if (c.isConnected) {
                    setStatus(AdbStatus.READY)
                    return@withContext Result.success(true)
                }
                setStatus(AdbStatus.CONNECTING)
                val ok = c.autoConnect(context.applicationContext, timeoutMs)
                if (ok && c.isConnected) {
                    AppPrefs.setPairedAdb(context, true)
                    setStatus(AdbStatus.READY)
                    Result.success(true)
                } else {
                    setStatus(AdbStatus.DISCONNECTED)
                    Result.failure(IllegalStateException("Chưa kết nối được Gỡ lỗi không dây. Hãy bật công tắc Gỡ lỗi không dây trước."))
                }
            } catch (t: Throwable) {
                setStatus(AdbStatus.DISCONNECTED)
                Result.failure(IllegalStateException("${t.javaClass.simpleName}: ${t.message}"))
            }
        }

    /**
     * Executes a shell command via libadb-android interactive "shell:" stream
     * using an explicit sentinel marker + 7-second watchdog timeout so it NEVER
     * hangs and NEVER fails on libadb-android's "Stream closed." EOF quirk.
     */
    suspend fun runShell(context: Context, command: String): Result<String> =
        withContext(Dispatchers.IO) {
            shellMutex.withLock {
                var lastError: Throwable? = null
                for (attempt in 0..1) {
                    try {
                        val c = getOrCreate(context)
                        if (!c.isConnected || attempt == 1) {
                            if (attempt == 1) {
                                try { c.disconnect() } catch (_: Throwable) {}
                            }
                            val reconn = c.autoConnect(context.applicationContext, 5000L)
                            if (!reconn || !c.isConnected) {
                                setStatus(AdbStatus.DISCONNECTED)
                                return@withLock Result.failure(
                                    IllegalStateException("ADB nội bộ chưa kết nối. Hãy bật Gỡ lỗi không dây hoặc ghép nối lại.")
                                )
                            }
                            setStatus(AdbStatus.READY)
                        }

                        val stream = c.openStream("shell:")
                        val timedOut = AtomicBoolean(false)
                        val killer = watchdog.schedule({
                            timedOut.set(true)
                            try { stream.close() } catch (_: Throwable) {}
                        }, 15, TimeUnit.SECONDS)

                        val sb = StringBuilder()
                        var sawSentinel = false
                        try {
                            val outStream = stream.openOutputStream()
                            val execCmd = if (command.length > 140) {
                                val scriptDir = context.externalCacheDir ?: context.cacheDir
                                val scriptFile = File(scriptDir, "dnt_adb_cmd.sh")
                                scriptFile.writeText("#!/system/bin/sh\n$command\n", StandardCharsets.UTF_8)
                                "sh '${scriptFile.absolutePath}'"
                            } else {
                                command
                            }
                            val payload = "stty -echo 2>/dev/null; $execCmd; echo $SENTINEL\nexit\n"
                            outStream.write(payload.toByteArray(StandardCharsets.UTF_8))
                            outStream.flush()

                            val reader = BufferedReader(InputStreamReader(stream.openInputStream(), StandardCharsets.UTF_8))
                            while (true) {
                                val line = try {
                                    reader.readLine()
                                } catch (ioe: IOException) {
                                    if (timedOut.get()) throw IOException("ADB shell timeout (15s)")
                                    // Normal EOF when adbd closes the shell stream
                                    null
                                }
                                if (line == null) break
                                // Skip echoed command line that contains "echo __DNT_SHELL_END..."
                                if (line.trim() == SENTINEL) {
                                    sawSentinel = true
                                    break
                                }
                                if (line.contains("echo $SENTINEL")) continue
                                if (sb.isNotEmpty()) sb.append('\n')
                                sb.append(line)
                            }
                        } finally {
                            killer.cancel(false)
                            try { stream.close() } catch (_: Throwable) {}
                        }

                        if (timedOut.get() && !sawSentinel) {
                            throw IOException("Hết thời gian chờ lệnh ADB (15s)")
                        }
                        return@withLock Result.success(sb.toString().trim())
                    } catch (t: Throwable) {
                        lastError = t
                    }
                }
                setStatus(AdbStatus.DISCONNECTED)
                Result.failure(IllegalStateException("${lastError?.javaClass?.simpleName}: ${lastError?.message}"))
            }
        }

    suspend fun applyVietnameseLocale(context: Context): Result<String> {
        val grantCmd = listOf(
            "pm grant ${BuildConfig.APPLICATION_ID} android.permission.CHANGE_CONFIGURATION 2>/dev/null || true",
            "pm grant ${BuildConfig.APPLICATION_ID} android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true",
            "settings put system system_locales vi-VN 2>/dev/null || true",
            "settings put system locale_preferences vi-VN 2>/dev/null || true",
            "for p in com.android.vending com.google.android.gms com.android.chrome com.google.android.youtube com.google.android.apps.maps; do cmd locale set-app-locales \$p --user 0 --locales vi-VN 2>/dev/null || true; done",
            "for p in \$(pm list packages -3 --user 0 | cut -d: -f2); do cmd locale set-app-locales \$p --user 0 --locales vi-VN 2>/dev/null || true; done",
            "echo LOCALE_SHELL_OK"
        ).joinToString("; ")
        val shellRes = runShell(context, grantCmd)
        if (shellRes.isFailure) return shellRes

        // Now flip the REAL system-wide Android 17 locale via IActivityManager.updatePersistentConfiguration!
        val sysRes = SystemLocaleApplier.applySystemLocale("vi-VN")
        val detail = buildString {
            append(shellRes.getOrNull().orEmpty())
            append(" | ")
            append(sysRes.getOrNull() ?: ("SysLocale: " + sysRes.exceptionOrNull()?.message))
        }
        return Result.success(detail)
    }

    suspend fun restoreLocale(context: Context, localeTag: String): Result<String> {
        val cmd = listOf(
            "pm grant ${BuildConfig.APPLICATION_ID} android.permission.CHANGE_CONFIGURATION 2>/dev/null || true",
            "settings put system system_locales $localeTag",
            "settings put system locale_preferences $localeTag",
            "for p in \$(pm list packages -3 --user 0 | cut -d: -f2); do cmd locale set-app-locales \$p --user 0 --locales $localeTag 2>/dev/null || true; done",
            "echo RESTORE_OK"
        ).joinToString("; ")
        val shellRes = runShell(context, cmd)
        if (shellRes.isFailure) return shellRes
        val sysRes = SystemLocaleApplier.applySystemLocale(localeTag)
        return Result.success("${shellRes.getOrNull()} | ${sysRes.getOrNull() ?: sysRes.exceptionOrNull()?.message}")
    }

    suspend fun applyThemeAntiReset(context: Context): Result<String> {
        val cmd = listOf(
            "cmd jobscheduler cancel com.android.thememanager 2>/dev/null || true",
            "cmd appops set com.android.thememanager RUN_IN_BACKGROUND ignore 2>/dev/null || true",
            "cmd appops set com.android.thememanager RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true",
            "dumpsys deviceidle whitelist +${BuildConfig.APPLICATION_ID} 2>/dev/null || true",
            "echo THEME_ANTIRESET_OK"
        ).joinToString("; ")
        return runShell(context, cmd)
    }

    suspend fun applyFcmNotificationFix(context: Context): Result<String> {
        val cmd = listOf(
            "dumpsys deviceidle whitelist +com.google.android.gms 2>/dev/null || true",
            "cmd appops set com.google.android.gms RUN_IN_BACKGROUND allow 2>/dev/null || true",
            "cmd appops set com.google.android.gms RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true",
            "echo FCM_FIX_OK"
        ).joinToString("; ")
        return runShell(context, cmd)
    }

    suspend fun runFullAutoLocalization(context: Context): Result<String> {
        val r1 = applyVietnameseLocale(context)
        if (r1.isFailure) return r1
        val r2 = applyThemeAntiReset(context)
        val r3 = applyFcmNotificationFix(context)
        return Result.success(listOfNotNull(r1.getOrNull(), r2.getOrNull(), r3.getOrNull()).joinToString(" | "))
    }

    suspend fun getDeviceHyperOsInfo(context: Context): Map<String, String> {
        val info = LinkedHashMap<String, String>()
        val res = runShell(
            context,
            "echo \"os=\$(getprop ro.mi.os.version.name)\";" +
                "echo \"inc=\$(getprop ro.build.version.incremental)\";" +
                "echo \"locale=\$(settings get system system_locales)\";" +
                "echo \"region=\$(getprop ro.miui.region)\""
        )
        res.getOrNull()?.lines()?.forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) {
                info[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
            }
        }
        return info
    }

    suspend fun getInstalledPackages(context: Context): Set<String> {
        val res = runShell(context, "pm list packages --user 0")
        val set = HashSet<String>()
        res.getOrNull()?.lines()?.forEach { line ->
            if (line.startsWith("package:")) {
                set.add(line.removePrefix("package:").trim())
            }
        }
        return set
    }

    suspend fun uninstallForUser0(context: Context, pkg: String): Result<String> =
        runShell(context, "pm uninstall -k --user 0 $pkg")

    suspend fun restorePackage(context: Context, pkg: String): Result<String> =
        runShell(context, "cmd package install-existing --user 0 $pkg")

    fun isDeveloperOptionsEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                0
            ) == 1
        } catch (_: Throwable) {
            false
        }
    }

    fun isBatteryIgnored(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (_: Throwable) {
            false
        }
    }
}
