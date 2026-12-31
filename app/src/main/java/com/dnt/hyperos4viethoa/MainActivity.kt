package com.dnt.hyperos4viethoa

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.dnt.hyperos4viethoa.adb.AdbPairingService
import com.dnt.hyperos4viethoa.adb.AdbStatus
import com.dnt.hyperos4viethoa.adb.LocalAdbManager
import com.dnt.hyperos4viethoa.data.AppPrefs
import com.dnt.hyperos4viethoa.data.BloatwareCatalog
import com.dnt.hyperos4viethoa.data.BloatwareItem
import com.dnt.hyperos4viethoa.data.DictionaryRepository
import com.dnt.hyperos4viethoa.databinding.ActivityMainBinding
import com.dnt.hyperos4viethoa.theme.DirectThemeInjector
import com.dnt.hyperos4viethoa.theme.HyperOsThemeBuilder
import com.dnt.hyperos4viethoa.theme.ThemeBuildResult
import com.dnt.hyperos4viethoa.theme.ThemeModeOption
import com.dnt.hyperos4viethoa.ui.BloatwareAdapter
import com.dnt.hyperos4viethoa.ui.DictAdapter
import com.dnt.hyperos4viethoa.updater.InAppUpdater
import com.dnt.hyperos4viethoa.updater.ReleaseInfo
import com.dnt.hyperos4viethoa.updater.UpdateCheckResult
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dictAdapter: DictAdapter
    private lateinit var bloatAdapter: BloatwareAdapter

    private val bloatItems: MutableList<BloatwareItem> = BloatwareCatalog.getCatalog().toMutableList()
    private var pendingRelease: ReleaseInfo? = null
    private var downloadedApkFile: File? = null
    private var lastBuiltMtz: ThemeBuildResult? = null
    private var isVietnameseLocaleApplied: Boolean = false
    private var pendingActionAfterNotifPerm: (() -> Unit)? = null

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshAutoPilotChecklist()
        if (granted) {
            toast("Đã cấp quyền Thông báo!")
            val next = pendingActionAfterNotifPerm
            pendingActionAfterNotifPerm = null
            next?.invoke()
        } else {
            pendingActionAfterNotifPerm = null
            toast("Bạn có thể bật Thông báo hoặc nhập mã 6 số trực tiếp trong app.")
        }
    }

    private val pickMtzLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            injectExistingMtz(uri)
        }
    }

    private val adbStatusListener: (AdbStatus) -> Unit = { status ->
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                updateAdbUi(status)
                refreshAutoPilotChecklist()
                if (status == AdbStatus.READY) {
                    refreshDeviceAndPackages()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                File(filesDir, "last_crash.txt").writeText(
                    "${throwable.javaClass.name}: ${throwable.message}\n" +
                        throwable.stackTraceToString().take(3000)
                )
            } catch (_: Throwable) {
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        DictionaryRepository.ensureLoaded(this)

        setupBottomNav()
        setupOverviewTab()
        setupThemeTab()
        setupDictionaryTab()
        setupDebloatTab()
        setupUpdaterUi()

        LocalAdbManager.addStatusListener(adbStatusListener)
        requestNotificationPermissionIfNeeded(silent = true)

        checkForUpdates(autoDownload = AppPrefs.isAutoDownloadUpdateEnabled(this), silentIfUpToDate = true)
    }

    override fun onResume() {
        super.onResume()
        updateAdbUi(LocalAdbManager.getStatus())
        refreshDeviceSummaryBase()
        refreshAutoPilotChecklist()
        if (AppPrefs.hasPairedAdb(this) && !LocalAdbManager.isConnected()) {
            lifecycleScope.launch {
                val res = LocalAdbManager.autoConnect(this@MainActivity, 3000L)
                if (res.isSuccess) {
                    refreshDeviceAndPackages()
                    refreshAutoPilotChecklist()
                }
            }
        }
    }

    override fun onDestroy() {
        LocalAdbManager.removeStatusListener(adbStatusListener)
        super.onDestroy()
    }

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestNotificationPermissionIfNeeded(silent: Boolean, onGranted: (() -> Unit)? = null) {
        if (hasNotificationPermission()) {
            onGranted?.invoke()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pendingActionAfterNotifPerm = onGranted
            if (!silent) {
                toast("Đang xin quyền Thông báo để hỗ trợ ghép nối 6 số...")
            }
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            onGranted?.invoke()
        }
    }

    private fun refreshAutoPilotChecklist() {
        val notifOk = hasNotificationPermission()
        val adbOk = LocalAdbManager.isConnected()
        val localeTag = Locale.getDefault().toLanguageTag()
        val localeOk = isVietnameseLocaleApplied || localeTag.startsWith("vi", ignoreCase = true)
        val mtzOk = lastBuiltMtz != null

        val lines = listOf(
            "${if (notifOk) "✅" else "⏳"} 1. Quyền Thông báo (hỗ trợ ghép nối 6 số)",
            "${if (adbOk) "✅" else "⏳"} 2. Kết nối ADB nội bộ (ghép nối 1 lần, không cần Shizuku)",
            "${if (localeOk) "✅" else "⏳"} 3. Ngôn ngữ gốc vi-VN (100% app ngoài Tiếng Việt)",
            "${if (mtzOk) "✅" else "⏳"} 4. Gói Theme Việt hoá gốc (.mtz) + Chống Reset chủ đề"
        )
        binding.tvChecklistStatus.text = lines.joinToString("\n")

        binding.btnAutoPilot.text = when {
            !notifOk -> "Tự động bước 1: Cấp quyền Thông báo"
            !adbOk -> "Tự động bước 2: Ghép nối Gỡ lỗi không dây (1 lần)"
            !localeOk -> "Việt Hoá Gốc 1 Chạm (vi-VN + Nạp thẳng Theme)"
            !mtzOk -> "Việt Hoá Gốc 1 Chạm (Nạp thẳng vào Chủ đề)"
            else -> "✅ Sẵn sàng • Mở Theme Store áp dụng ngay"
        }
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            binding.tabOverview.visibility = if (item.itemId == R.id.nav_overview) View.VISIBLE else View.GONE
            binding.tabTheme.visibility = if (item.itemId == R.id.nav_theme) View.VISIBLE else View.GONE
            binding.tabDictionary.visibility = if (item.itemId == R.id.nav_dictionary) View.VISIBLE else View.GONE
            binding.tabDebloat.visibility = if (item.itemId == R.id.nav_debloat) View.VISIBLE else View.GONE
            true
        }
    }

    private fun setupOverviewTab() {
        binding.btnAutoPilot.setOnClickListener { runAutoPilot() }

        binding.btnShizukuAction.setOnClickListener {
            if (LocalAdbManager.isConnected()) {
                toast("ADB nội bộ đã kết nối sẵn sàng!")
            } else {
                startWirelessPairingFlow()
            }
        }

        binding.btnOpenDevOptions.setOnClickListener {
            openWirelessDebuggingSettingsSmart()
        }

        binding.btnApplyViLocale.setOnClickListener {
            lifecycleScope.launch {
                val res = LocalAdbManager.runFullAutoLocalization(this@MainActivity)
                res.onSuccess { out ->
                    isVietnameseLocaleApplied = true
                    appendLog("Việt hoá gốc + FCM: $out")
                    toast("Đã ép vi-VN + Chống Reset chủ đề + Fix FCM!")
                    refreshDeviceAndPackages()
                    refreshAutoPilotChecklist()
                }.onFailure { err ->
                    appendLog("Lỗi ADB: ${err.message}")
                    toast(err.message ?: "Chưa kết nối ADB nội bộ")
                }
            }
        }

        binding.btnRestoreEnLocale.setOnClickListener {
            lifecycleScope.launch {
                val res = LocalAdbManager.restoreLocale(this@MainActivity, "en-US")
                res.onSuccess { out ->
                    isVietnameseLocaleApplied = false
                    appendLog("Khôi phục en-US: $out")
                    toast("Đã khôi phục ngôn ngữ gốc en-US!")
                    refreshDeviceAndPackages()
                    refreshAutoPilotChecklist()
                }.onFailure { err ->
                    appendLog("Lỗi khôi phục: ${err.message}")
                    toast(err.message ?: "Chưa kết nối ADB nội bộ")
                }
            }
        }

        binding.btnGoToThemeTab.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_theme
        }
    }

    private fun setupThemeTab() {
        binding.btnBuildNativeMtz.setOnClickListener {
            buildNativeThemePackage()
        }

        binding.btnInjectExistingMtz.setOnClickListener {
            try {
                pickMtzLauncher.launch(arrayOf("*/*"))
            } catch (_: Throwable) {
                toast("Không mở được trình chọn file.")
            }
        }

        binding.btnOpenThemeStore.setOnClickListener {
            openXiaomiThemeStore()
        }

        binding.btnShareMtz.setOnClickListener {
            val built = lastBuiltMtz
            if (built == null || !built.cacheFile.exists()) {
                toast("Hãy bấm 'Quét ROM máy & Tạo Theme Việt Hoá (.mtz)' trước.")
                return@setOnClickListener
            }
            openOrShareMtz(built.cacheFile)
        }

        binding.btnAntiResetTheme.setOnClickListener {
            lifecycleScope.launch {
                val res = LocalAdbManager.applyThemeAntiReset(this@MainActivity)
                res.onSuccess { out ->
                    appendLog("Chống Reset chủ đề: $out")
                    toast("Đã hủy lịch tự hoàn nguyên chủ đề! Hãy khóa đa nhiệm app Chủ đề (Themes) nữa cho chắc chắn 100%.")
                }.onFailure { err ->
                    toast(err.message ?: "Cần ghép nối ADB nội bộ trước.")
                }
            }
        }

        binding.btnFixFcmNotifications.setOnClickListener {
            lifecycleScope.launch {
                val res = LocalAdbManager.applyFcmNotificationFix(this@MainActivity)
                res.onSuccess { out ->
                    appendLog("Fix FCM: $out")
                    toast("Đã bảo vệ Google Play Services khỏi ngủ đông trên HyperOS 4!")
                }.onFailure { err ->
                    toast(err.message ?: "Cần ghép nối ADB nội bộ trước.")
                }
            }
        }
    }

    private fun selectedThemeMode(): ThemeModeOption = when {
        binding.rbThemeDark.isChecked -> ThemeModeOption.DARK_ONLY
        binding.rbThemeLight.isChecked -> ThemeModeOption.LIGHT_ONLY
        else -> ThemeModeOption.BOTH
    }

    private fun buildNativeThemePackage() {
        binding.btnBuildNativeMtz.isEnabled = false
        binding.tvMtzBuildResult.text = "Đang quét resources.arsc trên máy & nạp thẳng vào Chủ đề (Themes)..."
        lifecycleScope.launch {
            try {
                if (LocalAdbManager.isConnected()) {
                    val injRes = DirectThemeInjector.buildAndInjectOneTap(this@MainActivity, selectedThemeMode())
                    injRes.onSuccess { info ->
                        appendLog("Nạp Theme gốc: ok=${info.injectedToThemeManager}, ${info.totalStrings} chuỗi | ${info.diagnosticLog}")
                        if (info.needsFreeThemeDownload) {
                            showNeedFreeThemeDialog(info.totalStrings)
                        } else if (info.injectedToThemeManager) {
                            binding.tvMtzBuildResult.text =
                                "✅ Đã bơm ${info.totalStrings} chuỗi Tiếng Việt vào ${info.targetThemeTitle}!\n" +
                                    "• Vào Sao lưu & Khôi phục → Khôi phục (Restore) bản mới nhất → mở Chủ đề bấm Apply."
                            toast("Đã bơm Tiếng Việt vào file Backup! Mở Sao lưu & Khôi phục bấm Restore ngay!")
                            openMiuiBackupRestore()
                        } else {
                            binding.tvMtzBuildResult.text =
                                "⚠️ Chưa nạp được (${info.diagnosticLog}).\n" +
                                    "• Đã lưu file .mtz (${info.totalStrings} chuỗi) tại: ${info.mtzPath}"
                            toast("Đã tạo file .mtz tại ${info.mtzPath}")
                        }
                    }.onFailure { err ->
                        binding.tvMtzBuildResult.text = "Lỗi nạp Theme: ${err.message}"
                        toast("Lỗi: ${err.message}")
                    }
                } else {
                    val res = HyperOsThemeBuilder.buildNativeMtz(this@MainActivity, selectedThemeMode())
                    res.onSuccess { info ->
                        lastBuiltMtz = info
                        binding.tvMtzBuildResult.text =
                            "✅ Đã tạo file .mtz (${info.sizeKb} KB, ${info.totalStringsMatched} chuỗi)\n" +
                                "• Lưu tại: ${info.publicDisplayPath}\n" +
                                "• Kết nối ADB nội bộ để tự nạp thẳng vào app Chủ đề."
                        toast("Đã tạo file .mtz (${info.sizeKb} KB)!")
                    }.onFailure { err ->
                        binding.tvMtzBuildResult.text = "Lỗi tạo gói .mtz: ${err.message}"
                        toast("Lỗi: ${err.message}")
                    }
                }
            } finally {
                binding.btnBuildNativeMtz.isEnabled = true
                refreshAutoPilotChecklist()
            }
        }
    }

    private fun injectExistingMtz(uri: Uri) {
        binding.tvMtzBuildResult.text = "Đang chèn Tiếng Việt HyperOS 4 vào file .mtz đã chọn..."
        lifecycleScope.launch {
            val res = HyperOsThemeBuilder.injectIntoExistingMtz(this@MainActivity, uri, selectedThemeMode())
            res.onSuccess { info ->
                lastBuiltMtz = info
                binding.tvMtzBuildResult.text =
                    "✅ Đã Việt hoá file .mtz thành công (${info.sizeKb} KB, ${info.totalStringsMatched} chuỗi)\n" +
                        "• Lưu tại: ${info.publicDisplayPath}"
                appendLog("Inject MTZ: ${info.publicDisplayPath}")
                toast("Đã Việt hoá xong file .mtz! Lưu tại ${info.publicDisplayPath}")
            }.onFailure { err ->
                binding.tvMtzBuildResult.text = "Lỗi Việt hoá .mtz: ${err.message}"
                toast("Lỗi: ${err.message}")
            }
        }
    }

    private fun showNeedFreeThemeDialog(totalStrings: Int) {
        AlertDialog.Builder(this)
            .setTitle("Tạo 1 bản sao lưu Chủ đề (chỉ 1 lần)")
            .setMessage(
                "App đã trích xuất xong $totalStrings chuỗi Tiếng Việt gốc từ ROM máy bạn!\n\n" +
                    "Do app Chủ đề HyperOS 4 nguyên bản đã ẩn nút Import .mtz, bạn chỉ cần làm đúng 1 lần:\n" +
                    "1. Bấm nút bên dưới để mở Sao lưu & khôi phục (Backup & Restore)\n" +
                    "2. Chọn Thiết bị di động → Bỏ chọn tất cả → chỉ tích duy nhất mục Chủ đề (Themes) → bấm Sao lưu (mất 3 giây)\n" +
                    "3. Quay lại app này bấm lại 'Việt Hoá Gốc 1 Chạm' để tự bơm Tiếng Việt vào file sao lưu!"
            )
            .setPositiveButton("Mở Sao lưu & Khôi phục") { _, _ ->
                openMiuiBackupRestore()
            }
            .setNegativeButton("Để sau", null)
            .show()
    }

    private fun openMiuiBackupRestore() {
        val candidates = listOf(
            Intent().setClassName("com.miui.backup", "com.miui.backup.BackupActivity"),
            packageManager.getLaunchIntentForPackage("com.miui.backup"),
            Intent(android.provider.Settings.ACTION_SETTINGS)
        )
        for (it in candidates) {
            if (it == null) continue
            try {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(it)
                return
            } catch (_: Throwable) {
            }
        }
    }

    private fun openXiaomiThemeStore() {
        val pkgs = listOf("com.android.thememanager", "com.xiaomi.thememanager")
        for (p in pkgs) {
            val intent = packageManager.getLaunchIntentForPackage(p)
            if (intent != null) {
                startActivity(intent)
                return
            }
        }
        toast("Không tìm thấy ứng dụng Chủ đề (Themes) trên máy.")
    }

    private fun openOrShareMtz(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/octet-stream")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(Intent.createChooser(intent, "Mở gói Theme Việt hoá (.mtz)"))
        } catch (t: Throwable) {
            toast("File đã lưu sẵn trong thư mục Download/HyperOS4-VietHoa/")
        }
    }

    private fun runAutoPilot() {
        if (!hasNotificationPermission()) {
            requestNotificationPermissionIfNeeded(silent = false) { runAutoPilot() }
            return
        }
        lifecycleScope.launch {
            if (!LocalAdbManager.isConnected()) {
                if (AppPrefs.hasPairedAdb(this@MainActivity)) {
                    binding.btnAutoPilot.isEnabled = false
                    binding.btnAutoPilot.text = "Đang tự kết nối ADB nội bộ..."
                    val connRes = LocalAdbManager.autoConnect(this@MainActivity, 4000L)
                    binding.btnAutoPilot.isEnabled = true
                    if (connRes.isFailure) {
                        refreshAutoPilotChecklist()
                        startWirelessPairingFlow()
                        return@launch
                    }
                } else {
                    startWirelessPairingFlow()
                    return@launch
                }
            }

            binding.btnAutoPilot.isEnabled = false
            try {
                // Bước A: Ép vi-VN + Fix FCM + Chống Reset qua ADB nội bộ
                binding.btnAutoPilot.text = "1/2 Đang ép Tiếng Việt gốc (vi-VN) & Fix FCM..."
                val locRes = LocalAdbManager.runFullAutoLocalization(this@MainActivity)
                locRes.onSuccess { out ->
                    isVietnameseLocaleApplied = true
                    appendLog("ADB vi-VN + FCM: $out")
                    refreshDeviceAndPackages()
                }.onFailure { err ->
                    appendLog("Lỗi ADB: ${err.message}")
                    toast(err.message ?: "Lỗi kết nối ADB nội bộ")
                    return@launch
                }

                // Bước B: Quét ROM máy, tạo gói Theme gốc & nạp thẳng vào Chủ đề (Themes) qua ADB!
                binding.btnAutoPilot.text = "2/2 Đang quét ROM & nạp thẳng Theme Việt hoá..."
                val injRes = DirectThemeInjector.buildAndInjectOneTap(this@MainActivity, selectedThemeMode())
                injRes.onSuccess { info ->
                    appendLog("Nạp Theme gốc: ok=${info.injectedToThemeManager}, ${info.totalStrings} chuỗi | ${info.diagnosticLog}")
                    if (info.needsFreeThemeDownload) {
                        showNeedFreeThemeDialog(info.totalStrings)
                    } else if (info.injectedToThemeManager) {
                        binding.tvThemeSummaryStatus.text =
                            "✅ Đã bơm ${info.totalStrings} chuỗi Tiếng Việt vào ${info.targetThemeTitle}!"
                        binding.tvMtzBuildResult.text =
                            "✅ Đã bơm Tiếng Việt vào file Sao lưu Chủ đề (${info.totalStrings} chuỗi)!\nBấm Khôi phục (Restore) bản mới nhất rồi mở Chủ đề bấm Apply."
                        toast("Đã bơm xong! Chọn Khôi phục (Restore) bản sao lưu mới nhất là xong!")
                        openMiuiBackupRestore()
                    } else {
                        binding.tvThemeSummaryStatus.text =
                            "Đã tạo ${info.mtzPath} (${info.totalStrings} chuỗi). Chi tiết: ${info.diagnosticLog}"
                        binding.tvMtzBuildResult.text =
                            "⚠️ Chưa nạp được (${info.diagnosticLog}). File .mtz đã lưu tại ${info.mtzPath}."
                        toast("Xem Nhật ký thao tác để kiểm tra chi tiết!")
                    }
                }.onFailure { err ->
                    appendLog("Lỗi nạp Theme: ${err.message}")
                    toast("Lỗi nạp Theme: ${err.message}")
                }
            } finally {
                binding.btnAutoPilot.isEnabled = true
                refreshAutoPilotChecklist()
            }
        }
    }

    private fun startWirelessPairingFlow() {
        if (!LocalAdbManager.isDeveloperOptionsEnabled(this)) {
            AlertDialog.Builder(this)
                .setTitle("Bật Tùy chọn nhà phát triển (1 lần)")
                .setMessage(
                    "Máy bạn chưa bật Tùy chọn nhà phát triển.\n\n" +
                        "App sẽ mở thẳng trang Thông tin thiết bị cho bạn:\n" +
                        "• Chạm 7 lần liên tiếp vào dòng 'Phiên bản HĐH / OS version'.\n" +
                        "• Sau đó quay lại app này!"
                )
                .setPositiveButton("Mở Thông tin thiết bị") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
                    } catch (_: Exception) {
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    }
                }
                .setNegativeButton("Để sau", null)
                .show()
            return
        }

        val svcIntent = Intent(this, AdbPairingService::class.java).apply {
            action = AdbPairingService.ACTION_START
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
        } catch (_: Throwable) {
        }

        AlertDialog.Builder(this)
            .setTitle("Ghép nối Gỡ lỗi không dây (1 lần duy nhất)")
            .setMessage(
                "App đã bật bộ tìm cổng ngầm. Chọn 1 trong 2 cách:\n\n" +
                    "• Cách 1 (Nhanh nhất): Mở Gỡ lỗi không dây → 'Ghép nối bằng mã' → vuốt thông báo xuống bấm 'Nhập mã 6 số'.\n" +
                    "• Cách 2 (Chắc chắn 100%): Mở app này dạng Cửa sổ nổi / Chia đôi màn hình cùng trang Gỡ lỗi không dây rồi bấm 'Nhập mã 6 số' bên dưới (cổng tự điền sẵn)."
            )
            .setPositiveButton("Mở Gỡ lỗi không dây") { _, _ ->
                openWirelessDebuggingSettingsSmart()
            }
            .setNeutralButton("Nhập mã 6 số") { _, _ ->
                showManualPairingDialog()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun showManualPairingDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val detectedPort = AdbPairingService.discoveredPort
        val detectedHost = AdbPairingService.discoveredHost
        val etPort = EditText(this).apply {
            hint = "Cổng ghép nối (5 số, VD: 37123)"
            inputType = InputType.TYPE_CLASS_NUMBER
            if (detectedPort > 0) setText(detectedPort.toString())
        }
        val etCode = EditText(this).apply {
            hint = "Mã ghép nối Wi-Fi (6 số)"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        layout.addView(etPort)
        layout.addView(etCode)

        val subtitle = if (detectedPort > 0) {
            "Đã tự tìm thấy cổng: $detectedPort ($detectedHost)"
        } else {
            "Nhập 5 số sau dấu ':' và mã 6 số trên màn hình Gỡ lỗi không dây"
        }

        AlertDialog.Builder(this)
            .setTitle("Nhập mã ghép nối 6 số")
            .setMessage(subtitle)
            .setView(layout)
            .setPositiveButton("Ghép nối ngay") { _, _ ->
                val port = etPort.text.toString().trim().toIntOrNull() ?: 0
                val code = etCode.text.toString().trim()
                if (port <= 0 || code.length != 6) {
                    toast("Vui lòng nhập đúng Cổng (5 số) và Mã (6 số)!")
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    toast("Đang ghép nối cổng $port...")
                    val pairRes = LocalAdbManager.pair(this@MainActivity, detectedHost, port, code)
                    pairRes.onSuccess {
                        val connRes = LocalAdbManager.autoConnect(this@MainActivity, 8000L)
                        if (connRes.isSuccess) {
                            val autoRes = LocalAdbManager.runFullAutoLocalization(this@MainActivity)
                            isVietnameseLocaleApplied = true
                            appendLog("Ghép nối & Việt hoá gốc: ${autoRes.getOrNull() ?: "OK"}")
                            toast("Ghép nối thành công! Đã ép vi-VN & Fix FCM!")
                            refreshDeviceAndPackages()
                            refreshAutoPilotChecklist()
                        } else {
                            toast("Đã ghép nối! Hãy bấm 'Chạy Việt Hoá Gốc Ngay'.")
                        }
                    }.onFailure { err ->
                        appendLog("Lỗi ghép nối: ${err.message}")
                        toast(err.message ?: "Ghép nối thất bại")
                    }
                }
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    private fun openWirelessDebuggingSettingsSmart() {
        val candidates = listOf(
            Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS"),
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                return
            } catch (_: Throwable) {
            }
        }
    }

    private fun setupDictionaryTab() {
        dictAdapter = DictAdapter { entry ->
            DictionaryRepository.removeCustomEntry(this, entry.source)
            refreshDictList()
            toast("Đã xoá mục tuỳ chỉnh: ${entry.source}")
        }
        binding.rvDictionary.layoutManager = LinearLayoutManager(this)
        binding.rvDictionary.adapter = dictAdapter

        binding.etSearchDict.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshDictList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnAddDictEntry.setOnClickListener { showAddDictDialog() }
        binding.btnExportDict.setOnClickListener {
            val json = DictionaryRepository.exportCustomJson(this)
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("hyperos4_custom_dict", json))
            toast("Đã sao chép JSON từ điển tuỳ chỉnh vào bộ nhớ tạm!")
        }
        binding.btnImportDict.setOnClickListener { showImportDictDialog() }
        refreshDictList()
    }

    private fun setupDebloatTab() {
        bloatAdapter = BloatwareAdapter(
            onToggleSelect = { _, _ -> updateDebloatButtonText() },
            onRestoreClick = { item ->
                lifecycleScope.launch {
                    val res = LocalAdbManager.restorePackage(this@MainActivity, item.packageName)
                    res.onSuccess { out ->
                        appendLog("Khôi phục ${item.packageName}: $out")
                        toast("Đã khôi phục ${item.title}")
                        refreshDeviceAndPackages()
                    }.onFailure { err ->
                        toast(err.message ?: "Chưa kết nối ADB nội bộ")
                    }
                }
            }
        )
        binding.rvBloatware.layoutManager = LinearLayoutManager(this)
        binding.rvBloatware.adapter = bloatAdapter
        bloatAdapter.submitList(bloatItems)

        binding.btnSelectSafeBloat.setOnClickListener {
            bloatItems.forEach { it.isSelected = it.isInstalled && it.safetyLevel == "Rất an toàn" }
            bloatAdapter.notifyDataSetChanged()
            updateDebloatButtonText()
        }

        binding.btnScanBloat.setOnClickListener {
            refreshDeviceAndPackages()
        }

        binding.btnRemoveSelectedBloat.setOnClickListener {
            val targets = bloatItems.filter { it.isSelected && it.isInstalled }
            if (targets.isEmpty()) {
                toast("Chưa chọn gói rác nào đang cài trên máy.")
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle("Gỡ ${targets.size} app rác China?")
                .setMessage("Thao tác dùng lệnh pm uninstall -k --user 0 (an toàn tuyệt đối, có thể khôi phục 1 chạm bất cứ lúc nào).")
                .setPositiveButton("Gỡ ngay") { _, _ ->
                    lifecycleScope.launch {
                        var ok = 0
                        for (item in targets) {
                            val r = LocalAdbManager.uninstallForUser0(this@MainActivity, item.packageName)
                            val out = r.getOrNull() ?: r.exceptionOrNull()?.message ?: ""
                            appendLog("Gỡ ${item.packageName}: $out")
                            if (out.contains("Success", ignoreCase = true)) {
                                ok++
                                item.isSelected = false
                            }
                        }
                        toast("Đã gỡ thành công $ok/${targets.size} gói!")
                        refreshDeviceAndPackages()
                    }
                }
                .setNegativeButton("Huỷ", null)
                .show()
        }
    }

    private fun setupUpdaterUi() {
        binding.tvUpdateStatus.text = "Phiên bản hiện tại: v${BuildConfig.VERSION_NAME}"
        binding.switchAutoUpdate.isChecked = AppPrefs.isAutoDownloadUpdateEnabled(this)
        binding.switchAutoUpdate.setOnCheckedChangeListener { _, isChecked ->
            AppPrefs.setAutoDownloadUpdateEnabled(this, isChecked)
        }
        binding.btnCheckUpdate.setOnClickListener {
            checkForUpdates(autoDownload = AppPrefs.isAutoDownloadUpdateEnabled(this), silentIfUpToDate = false)
        }
        binding.btnInstallUpdate.setOnClickListener {
            val ready = downloadedApkFile
            if (ready != null && ready.exists()) {
                val started = InAppUpdater.installApk(this, ready)
                if (!started) {
                    toast("Hãy cấp quyền 'Cài đặt ứng dụng không xác định' rồi bấm Cập nhật ngay lần nữa.")
                }
            } else {
                pendingRelease?.let { startDownloadUpdate(it) }
            }
        }
    }

    private fun checkForUpdates(autoDownload: Boolean, silentIfUpToDate: Boolean) {
        lifecycleScope.launch {
            if (!silentIfUpToDate) binding.tvUpdateStatus.text = "Đang kiểm tra bản cập nhật mới..."
            when (val res = InAppUpdater.checkLatestRelease(this@MainActivity)) {
                is UpdateCheckResult.UpToDate -> {
                    binding.tvUpdateStatus.text = "Bạn đang dùng bản mới nhất (v${res.currentVersion})."
                    binding.btnInstallUpdate.visibility = View.GONE
                    binding.progressUpdate.visibility = View.GONE
                    if (!silentIfUpToDate) toast("Đang ở phiên bản mới nhất!")
                }
                is UpdateCheckResult.UpdateAvailable -> {
                    pendingRelease = res.release
                    if (res.downloadedApk != null) {
                        downloadedApkFile = res.downloadedApk
                        binding.tvUpdateStatus.text = "Đã tải sẵn bản mới ${res.release.versionDisplay}. Bấm 'Cập nhật ngay'."
                        binding.btnInstallUpdate.text = "Cập nhật ngay"
                        binding.btnInstallUpdate.visibility = View.VISIBLE
                        binding.progressUpdate.visibility = View.GONE
                    } else if (autoDownload) {
                        startDownloadUpdate(res.release)
                    } else {
                        binding.tvUpdateStatus.text = "Có bản mới ${res.release.versionDisplay}."
                        binding.btnInstallUpdate.text = "Tải & Cập nhật"
                        binding.btnInstallUpdate.visibility = View.VISIBLE
                    }
                }
                is UpdateCheckResult.Error -> {
                    binding.tvUpdateStatus.text = if (!silentIfUpToDate) res.message else "Phiên bản hiện tại: v${BuildConfig.VERSION_NAME}"
                }
            }
        }
    }

    private fun startDownloadUpdate(release: ReleaseInfo) {
        lifecycleScope.launch {
            binding.tvUpdateStatus.text = "Đang tải ngầm bản mới ${release.versionDisplay}..."
            binding.progressUpdate.visibility = View.VISIBLE
            binding.progressUpdate.progress = 0
            binding.btnInstallUpdate.visibility = View.GONE

            val res = InAppUpdater.downloadApk(this@MainActivity, release) { pct ->
                runOnUiThread {
                    binding.progressUpdate.progress = pct
                    binding.tvUpdateStatus.text = "Đang tải ngầm ${release.versionDisplay} ($pct%)..."
                }
            }
            res.onSuccess { file ->
                downloadedApkFile = file
                binding.progressUpdate.visibility = View.GONE
                binding.tvUpdateStatus.text = "Đã tải xong ${release.versionDisplay}! Bấm 'Cập nhật ngay'."
                binding.btnInstallUpdate.text = "Cập nhật ngay"
                binding.btnInstallUpdate.visibility = View.VISIBLE
                toast("Đã tải xong bản cập nhật ${release.versionDisplay}!")
            }.onFailure { err ->
                binding.progressUpdate.visibility = View.GONE
                binding.tvUpdateStatus.text = "Tải thất bại: ${err.message}"
                binding.btnInstallUpdate.text = "Thử tải lại"
                binding.btnInstallUpdate.visibility = View.VISIBLE
            }
        }
    }

    private fun refreshDictList() {
        val q = binding.etSearchDict.text?.toString() ?: ""
        val list = DictionaryRepository.getAllEntries(this, q)
        dictAdapter.submitList(list)
        binding.tvDictStats.text =
            "Tổng từ điển Offline: ${DictionaryRepository.totalCount(this)} mục (Tuỳ chỉnh: ${DictionaryRepository.customCount(this)})"
    }

    private fun showAddDictDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etSrc = EditText(this).apply { hint = "Chữ gốc (Tiếng Trung hoặc Tiếng Anh)" }
        val etDst = EditText(this).apply { hint = "Nghĩa Tiếng Việt trong Theme gốc" }
        layout.addView(etSrc)
        layout.addView(etDst)

        AlertDialog.Builder(this)
            .setTitle("Thêm từ điển HyperOS 4")
            .setView(layout)
            .setPositiveButton("Lưu") { _, _ ->
                val s = etSrc.text.toString().trim()
                val d = etDst.text.toString().trim()
                if (s.isNotEmpty() && d.isNotEmpty()) {
                    DictionaryRepository.putCustomEntry(this, s, d)
                    refreshDictList()
                    toast("Đã thêm: $s → $d (tạo lại .mtz để áp dụng)")
                }
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    private fun showImportDictDialog() {
        val etJson = EditText(this).apply {
            hint = "{\"Settings\": \"Cài đặt\", \"WLAN\": \"Wi-Fi\"}"
            minLines = 4
        }
        AlertDialog.Builder(this)
            .setTitle("Nhập JSON từ điển tuỳ chỉnh")
            .setView(etJson)
            .setPositiveButton("Nhập") { _, _ ->
                try {
                    val count = DictionaryRepository.importCustomJson(this, etJson.text.toString())
                    refreshDictList()
                    toast("Đã nhập thành công $count mục!")
                } catch (e: Exception) {
                    toast("JSON không hợp lệ: ${e.message}")
                }
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    private fun updateAdbUi(status: AdbStatus) {
        when (status) {
            AdbStatus.DISCONNECTED -> {
                binding.tvShizukuStatus.text = "Chưa ghép nối • Ghép nối Gỡ lỗi không dây đúng 1 lần (không cần Shizuku)."
                binding.btnShizukuAction.text = "Ghép nối 6 số"
            }
            AdbStatus.PAIRING -> {
                binding.tvShizukuStatus.text = "Đang ghép nối Gỡ lỗi không dây nội bộ..."
                binding.btnShizukuAction.text = "Đang ghép nối..."
            }
            AdbStatus.CONNECTING -> {
                binding.tvShizukuStatus.text = "Đang tự kết nối ADB nội bộ..."
                binding.btnShizukuAction.text = "Đang kết nối..."
            }
            AdbStatus.READY -> {
                binding.tvShizukuStatus.text = "Đã kết nối ADB nội bộ (UID 2000) • Tự động hoàn toàn!"
                binding.btnShizukuAction.text = "Đã kết nối"
            }
        }
    }

    private fun refreshDeviceSummaryBase() {
        val locale = Locale.getDefault().toLanguageTag()
        binding.tvDeviceSummary.text =
            "${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n" +
                "Ngôn ngữ hiện tại: $locale"
    }

    private fun refreshDeviceAndPackages() {
        if (!LocalAdbManager.isConnected()) return
        lifecycleScope.launch {
            val info = LocalAdbManager.getDeviceHyperOsInfo(this@MainActivity)
            val osName = info["os"].orEmpty().ifEmpty { "HyperOS" }
            val inc = info["inc"].orEmpty()
            val loc = Locale.getDefault().toLanguageTag()
            if (loc.startsWith("vi", ignoreCase = true)) {
                isVietnameseLocaleApplied = true
            }
            binding.tvDeviceSummary.text =
                "${Build.MANUFACTURER} ${Build.MODEL} • $osName ($inc)\n" +
                    "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) • Locale: $loc"

            val installed = LocalAdbManager.getInstalledPackages(this@MainActivity)
            if (installed.isNotEmpty()) {
                bloatItems.forEach { it.isInstalled = installed.contains(it.packageName) }
                bloatAdapter.notifyDataSetChanged()
                updateDebloatButtonText()
            }
            refreshAutoPilotChecklist()
        }
    }

    private fun updateDebloatButtonText() {
        val sel = bloatItems.count { it.isSelected && it.isInstalled }
        val inst = bloatItems.count { it.isInstalled }
        binding.btnRemoveSelectedBloat.text = "Gỡ $sel gói đã chọn (Tìm thấy $inst gói China)"
    }

    private fun appendLog(msg: String) {
        val old = binding.tvLogOutput.text?.toString().orEmpty()
        val lines = (listOf(msg) + old.lines()).take(12)
        binding.tvLogOutput.text = lines.joinToString("\n")
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
