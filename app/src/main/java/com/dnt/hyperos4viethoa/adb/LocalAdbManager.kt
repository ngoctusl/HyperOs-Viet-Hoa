package com.dnt.hyperos4viethoa.adb

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.dnt.hyperos4viethoa.BuildConfig
import com.dnt.hyperos4viethoa.data.AppPrefs
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList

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
            val bcProvider = BouncyCastleProvider()
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val kp = kpg.generateKeyPair()
            privKey = kp.private

            val now = Date()
            val expiry = Date(now.time + 1000L * 60 * 60 * 24 * 365 * 25)
            val issuer = X500Name("CN=HyperOS4VietHoaDNT")
            val serial = BigInteger(64, SecureRandom())
            val builder = JcaX509v3CertificateBuilder(issuer, serial, now, expiry, issuer, kp.public)
            val signer = JcaContentSignerBuilder("SHA256withRSA")
                .setProvider(bcProvider)
                .build(privKey)
            val holder = builder.build(signer)
            cert = JcaX509CertificateConverter()
                .setProvider(bcProvider)
                .getCertificate(holder)

            keyFile.writeBytes(privKey.encoded)
            certFile.writeBytes(cert.encoded)
        }
    }

    override fun getPrivateKey(): PrivateKey = privKey
    override fun getCertificate(): Certificate = cert
    override fun getDeviceName(): String = "HyperOS4VietHoaDNT"
}

object LocalAdbManager {
    @Volatile
    private var conn: LocalAdbConnection? = null

    @Volatile
    private var status: AdbStatus = AdbStatus.DISCONNECTED

    private val listeners = CopyOnWriteArrayList<(AdbStatus) -> Unit>()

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
                val ok = getOrCreate(context).pair(host, port, code.trim())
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

    suspend fun autoConnect(context: Context, timeoutMs: Long = 8000L): Result<Boolean> =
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

    suspend fun runShell(context: Context, command: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val c = getOrCreate(context)
                if (!c.isConnected) {
                    val reconn = c.autoConnect(context.applicationContext, 6000L)
                    if (!reconn || !c.isConnected) {
                        setStatus(AdbStatus.DISCONNECTED)
                        return@withContext Result.failure(
                            IllegalStateException("ADB nội bộ chưa kết nối. Hãy ghép nối Gỡ lỗi không dây 1 lần trước.")
                        )
                    }
                    setStatus(AdbStatus.READY)
                }

                val stream = c.openStream("shell:$command")
                val out = ByteArrayOutputStream()
                stream.use { s ->
                    val input = s.openInputStream()
                    val buf = ByteArray(4096)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                    }
                }
                Result.success(out.toString(StandardCharsets.UTF_8.name()).trim())
            } catch (t: Throwable) {
                Result.failure(IllegalStateException("${t.javaClass.simpleName}: ${t.message}"))
            }
        }

    suspend fun applyVietnameseLocale(context: Context): Result<String> {
        val cmd = listOf(
            "settings put system system_locales vi-VN",
            "settings put system locale_preferences vi-VN",
            "setprop persist.sys.locale vi-VN 2>/dev/null || true",
            "pm grant ${BuildConfig.APPLICATION_ID} android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true",
            "echo \"system_locales=\$(settings get system system_locales)\""
        ).joinToString(" && ")
        return runShell(context, cmd)
    }

    suspend fun restoreLocale(context: Context, localeTag: String): Result<String> {
        val cmd = listOf(
            "settings put system system_locales $localeTag",
            "settings put system locale_preferences $localeTag",
            "setprop persist.sys.locale $localeTag 2>/dev/null || true",
            "echo \"system_locales=\$(settings get system system_locales)\""
        ).joinToString(" && ")
        return runShell(context, cmd)
    }

    suspend fun enableAccessibilityAndWhitelist(context: Context): Result<String> {
        val svc = "${BuildConfig.APPLICATION_ID}/com.dnt.hyperos4viethoa.translate.HyperOsTranslateAccessibilityService"
        val cmd = "CUR=\$(settings get secure enabled_accessibility_services); " +
            "if [ -z \"\$CUR\" ] || [ \"\$CUR\" = \"null\" ]; then " +
            "settings put secure enabled_accessibility_services \"$svc\"; " +
            "elif ! echo \"\$CUR\" | grep -q \"$svc\"; then " +
            "settings put secure enabled_accessibility_services \"\$CUR:$svc\"; fi; " +
            "settings put secure accessibility_enabled 1; " +
            "dumpsys deviceidle whitelist +${BuildConfig.APPLICATION_ID} 2>/dev/null || true; " +
            "echo ACCESSIBILITY_AUTO_OK"
        return runShell(context, cmd)
    }

    suspend fun runFullAutoLocalization(context: Context): Result<String> {
        val r1 = applyVietnameseLocale(context)
        if (r1.isFailure) return r1
        val r2 = enableAccessibilityAndWhitelist(context)
        return Result.success(listOfNotNull(r1.getOrNull(), r2.getOrNull()).joinToString(" | "))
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
