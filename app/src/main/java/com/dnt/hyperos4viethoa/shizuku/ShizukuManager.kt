package com.dnt.hyperos4viethoa.shizuku

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.dnt.hyperos4viethoa.BuildConfig
import com.dnt.hyperos4viethoa.IShellService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArrayList

enum class ShizukuStatus {
    NOT_RUNNING,
    NO_PERMISSION,
    CONNECTING,
    READY
}

object ShizukuManager {
    private const val REQUEST_CODE = 4004

    @Volatile
    private var shellService: IShellService? = null

    @Volatile
    private var isBinding = false

    private val listeners = CopyOnWriteArrayList<(ShizukuStatus) -> Unit>()

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, ShellUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            isBinding = false
            shellService = IShellService.Stub.asInterface(service)
            notifyListeners()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isBinding = false
            shellService = null
            notifyListeners()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        if (hasPermission()) {
            bindServiceIfNeeded()
        }
        notifyListeners()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shellService = null
        isBinding = false
        notifyListeners()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
                bindServiceIfNeeded()
            }
            notifyListeners()
        }

    private var registered = false

    fun init() {
        if (registered) return
        registered = true
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        if (isBinderAlive() && hasPermission()) {
            bindServiceIfNeeded()
        }
    }

    fun addStatusListener(listener: (ShizukuStatus) -> Unit) {
        listeners.add(listener)
        listener(getStatus())
    }

    fun removeStatusListener(listener: (ShizukuStatus) -> Unit) {
        listeners.remove(listener)
    }

    fun isBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        isBinderAlive() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun getStatus(): ShizukuStatus {
        if (!isBinderAlive()) return ShizukuStatus.NOT_RUNNING
        if (!hasPermission()) return ShizukuStatus.NO_PERMISSION
        if (shellService != null) return ShizukuStatus.READY
        return if (isBinding) ShizukuStatus.CONNECTING else ShizukuStatus.CONNECTING
    }

    fun requestPermissionOrBind() {
        if (!isBinderAlive()) {
            notifyListeners()
            return
        }
        if (!hasPermission()) {
            try {
                Shizuku.requestPermission(REQUEST_CODE)
            } catch (_: Throwable) {
            }
        } else {
            bindServiceIfNeeded()
        }
    }

    fun bindServiceIfNeeded() {
        if (!isBinderAlive() || !hasPermission()) return
        if (shellService != null || isBinding) return
        isBinding = true
        notifyListeners()
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (_: Throwable) {
            isBinding = false
            notifyListeners()
        }
    }

    suspend fun runShell(command: String): Result<String> = withContext(Dispatchers.IO) {
        val svc = shellService
        if (svc == null) {
            if (isBinderAlive() && hasPermission()) {
                bindServiceIfNeeded()
            }
            return@withContext Result.failure(IllegalStateException("Shizuku chưa sẵn sàng. Hãy mở Shizuku và cấp quyền."))
        }
        try {
            val out = svc.runCommand(command) ?: ""
            Result.success(out)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun applyVietnameseLocale(): Result<String> {
        val cmds = listOf(
            "settings put system system_locales vi-VN",
            "settings put system locale_preferences vi-VN",
            "setprop persist.sys.locale vi-VN 2>/dev/null || true",
            "pm grant ${BuildConfig.APPLICATION_ID} android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true",
            "echo \"system_locales=\$(settings get system system_locales)\""
        ).joinToString(" && ")
        return runShell(cmds)
    }

    suspend fun restoreLocale(localeTag: String): Result<String> {
        val cmds = listOf(
            "settings put system system_locales $localeTag",
            "settings put system locale_preferences $localeTag",
            "setprop persist.sys.locale $localeTag 2>/dev/null || true",
            "echo \"system_locales=\$(settings get system system_locales)\""
        ).joinToString(" && ")
        return runShell(cmds)
    }

    suspend fun getDeviceHyperOsInfo(): Map<String, String> {
        val info = LinkedHashMap<String, String>()
        val res = runShell(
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

    suspend fun getInstalledPackages(): Set<String> {
        val res = runShell("pm list packages --user 0")
        val set = HashSet<String>()
        res.getOrNull()?.lines()?.forEach { line ->
            if (line.startsWith("package:")) {
                set.add(line.removePrefix("package:").trim())
            }
        }
        return set
    }

    suspend fun uninstallForUser0(pkg: String): Result<String> =
        runShell("pm uninstall -k --user 0 $pkg")

    suspend fun restorePackage(pkg: String): Result<String> =
        runShell("cmd package install-existing --user 0 $pkg")

    private fun notifyListeners() {
        val st = getStatus()
        listeners.forEach { it(st) }
    }

    suspend fun enableAccessibilityAndWhitelist(): Result<String> {
        val svc = "${BuildConfig.APPLICATION_ID}/com.dnt.hyperos4viethoa.translate.HyperOsTranslateAccessibilityService"
        val cmd = """
            CUR=$(settings get secure enabled_accessibility_services)
            if [ -z "$CUR" ] || [ "$CUR" = "null" ]; then
                settings put secure enabled_accessibility_services "$svc"
            elif ! echo "$CUR" | grep -q "$svc"; then
                settings put secure enabled_accessibility_services "$CUR:$svc"
            fi
            settings put secure accessibility_enabled 1
            dumpsys deviceidle whitelist +${BuildConfig.APPLICATION_ID} 2>/dev/null || true
            dumpsys deviceidle whitelist +moe.shizuku.privileged.api 2>/dev/null || true
            echo "ACCESSIBILITY_AUTO_OK"
        """.trimIndent()
        return runShell(cmd)
    }

    suspend fun runFullAutoLocalization(): Result<String> {
        val r1 = applyVietnameseLocale()
        if (r1.isFailure) return r1
        val r2 = enableAccessibilityAndWhitelist()
        val combined = listOfNotNull(r1.getOrNull(), r2.getOrNull()).joinToString(" | ")
        return Result.success(combined)
    }

}
