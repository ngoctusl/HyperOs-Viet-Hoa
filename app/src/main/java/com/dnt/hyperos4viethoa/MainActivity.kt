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
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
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
import com.dnt.hyperos4viethoa.translate.HyperOsTranslateAccessibilityService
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
    private var autoRanOnce = false

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshChecklist()
        if (granted) {
            continueAfterNotifPermission()
        } else {
            showSimpleGuideDialog(
                "Cần quyền Thông báo",
                "Quyền này chỉ dùng để hiện ô nhập mã ghép nối 6 số ngay trên màn hình.\n\nBạn có thể bấm 'Nhập tay' nếu không muốn bật thông báo.",
                "Nhập tay 6 số"
            ) { showManualPairingDialog() }
        }
    }

    private val adbListener: (AdbStatus) -> Unit = { status ->
        runOnUiThread {
            updateAdbUi(status)
            refreshChecklist()
            if (status == AdbStatus.READY) {
                refreshDeviceAndPackages()
                if (!autoRanOnce) {
                    autoRanOnce = true
                    runFullAutoSetupSilently()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        DictionaryRepository.ensureLoaded(this)

        setupBottomNav()
        setupOverviewTab()
        setupOverlayTab()
        setupDictionaryTab()
        setupDebloatTab()
        setupUpdaterUi()

        LocalAdbManager.addStatusListener(adbListener)
        checkForUpdates(autoDownload = AppPrefs.isAutoDownloadUpdateEnabled(this), silentIfUpToDate = true)

        // Auto-request notification permission on first launch (Android 13+)
        if (!hasNotifPermission() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // Install crash recorder so any Android 17 error is logged cleanly
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                AppPrefs.saveLastCrash(
                    applicationContext,
                    "${throwable.javaClass.name}: ${throwable.message}\n" +
                        throwable.stackTrace.take(6).joinToString("\n") { "  at $it" }
                )
            } catch (_: Throwable) {
            }
            prevHandler?.uncaughtException(thread, throwable)
        }

        AppPrefs.getAndClearLastCrash(this)?.let { crashLog ->
            appendLog("Nhật ký lỗi lần trước:\n$crashLog")
        }

        // Only auto-connect ADB silently if the device was already paired before (avoids Android 17 startup crash)
        if (intent?.getBooleanExtra("open_manual_pairing", false) == true) {
            showManualPairingDialog()
        }

        if (AppPrefs.hasPairedAdb(this)) {
            lifecycleScope.launch {
                val res = LocalAdbManager.autoConnect(this@MainActivity, 4500L)
                res.onFailure { err ->
                    appendLog("Tự kết nối ADB: ${err.message}")
                }
                refreshChecklist()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateAccessibilityUi()
        updateAdbUi(LocalAdbManager.getStatus())
        refreshChecklist()
        if (LocalAdbManager.isConnected()) {
            refreshDeviceAndPackages()
        }
    }

    override fun onDestroy() {
        LocalAdbManager.removeStatusListener(adbListener)
        super.onDestroy()
    }

    private fun hasNotifPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun isVietnameseLocaleActive(): Boolean {
        val tag = Locale.getDefault().toLanguageTag().lowercase(Locale.ROOT)
        return tag.startsWith("vi")
    }

    private fun refreshChecklist() {
        val notifOk = hasNotifPermission()
        val adbOk = LocalAdbManager.isConnected()
        val viOk = isVietnameseLocaleActive()
        val accOk = HyperOsTranslateAccessibilityService.isRunning()
        val batOk = LocalAdbManager.isBatteryIgnored(this)

        fun icon(done: Boolean) = if (done) "✅" else "⏳"
        binding.tvChecklistStatus.text = buildString {
            append("${icon(notifOk)} 1. Quyền Thông báo (nhập mã ghép nối 6 số)\n")
            append("${icon(adbOk)} 2. Kết nối ADB nội bộ (chỉ ghép nối 1 lần duy nhất)\n")
            append("${icon(viOk)} 3. Ép Tiếng Việt (vi-VN) cho toàn bộ ứng dụng\n")
            append("${icon(accOk)} 4. Lớp phủ dịch Cài đặt HyperOS 4 (Offline)\n")
            append("${icon(batOk)} 5. Chống HyperOS tự tắt nền")
        }

        binding.btnAutoPilot.text = when {
            !notifOk -> "Tự động bước 1: Cấp quyền Thông báo"
            !adbOk -> "Tự động bước 2: Ghép nối Gỡ lỗi không dây (1 lần)"
            !viOk || !accOk || !batOk -> "Tự động hoàn tất mọi bước còn lại (1 chạm)"
            else -> "Đã Việt Hoá xong! Bấm để chạy kiểm tra lại"
        }
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            binding.tabOverview.visibility = if (item.itemId == R.id.nav_overview) View.VISIBLE else View.GONE
            binding.tabOverlay.visibility = if (item.itemId == R.id.nav_overlay) View.VISIBLE else View.GONE
            binding.tabDictionary.visibility = if (item.itemId == R.id.nav_dictionary) View.VISIBLE else View.GONE
            binding.tabDebloat.visibility = if (item.itemId == R.id.nav_debloat) View.VISIBLE else View.GONE
            true
        }
        binding.bottomNav.selectedItemId = R.id.nav_overview
    }

    private fun setupOverviewTab() {
        binding.tvDeviceSummary.text =
            "${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\nNgôn ngữ hiện tại: ${Locale.getDefault().toLanguageTag()}"

        binding.btnAutoPilot.setOnClickListener {
            runSmartNextStep()
        }

        binding.btnShizukuAction.setOnClickListener {
            beginWirelessPairingFlow()
        }

        binding.btnShizukuAction.setOnLongClickListener {
            showManualPairingDialog()
            true
        }

        binding.btnApplyViLocale.setOnClickListener {
            lifecycleScope.launch {
                appendLog("Đang ép system_locales = vi-VN qua ADB nội bộ...")
                val res = LocalAdbManager.applyVietnameseLocale(this@MainActivity)
                res.onSuccess { out ->
                    appendLog("Thành công: $out")
                    toast("Đã ép Tiếng Việt (vi-VN)! Mở lại ứng dụng hoặc khởi động lại máy.")
                    refreshDeviceAndPackages()
                    refreshChecklist()
                }.onFailure { err ->
                    appendLog("Lỗi: ${err.message}")
                    beginWirelessPairingFlow()
                }
            }
        }

        binding.btnRestoreEnLocale.setOnClickListener {
            lifecycleScope.launch {
                val res = LocalAdbManager.restoreLocale(this@MainActivity, "en-US")
                res.onSuccess { out ->
                    appendLog("Khôi phục en-US: $out")
                    toast("Đã chuyển lại tiếng Anh (en-US).")
                    refreshDeviceAndPackages()
                    refreshChecklist()
                }.onFailure { err ->
                    toast(err.message ?: "Chưa kết nối ADB nội bộ")
                }
            }
        }

        binding.btnOpenAccessibility.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                toast("Vào Cài đặt > Cài đặt bổ sung > Trợ năng > Ứng dụng đã tải xuống.")
            }
        }

        binding.btnOpenDevOptions.setOnClickListener {
            smartOpenDevOptionsOrAboutPhone()
        }

        binding.btnOpenAppInfo.setOnClickListener {
            openAppSettingsForBattery()
        }

        binding.btnOpenNotifSettings.setOnClickListener {
            openNotificationSettings()
        }
    }

    /**
     * Automatically executes the next incomplete step, or shows a super clear
     * short guide only for Android/HyperOS steps that strictly require user action.
     */
    private fun runSmartNextStep() {
        if (!hasNotifPermission() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (LocalAdbManager.isConnected()) {
            runFullAutoSetupSilently(showDoneToast = true)
            return
        }
        lifecycleScope.launch {
            appendLog("Đang thử tự động kết nối lại ADB nội bộ...")
            val auto = LocalAdbManager.autoConnect(this@MainActivity, 4500L)
            if (auto.isSuccess) {
                runFullAutoSetupSilently(showDoneToast = true)
            } else {
                continueAfterNotifPermission()
            }
        }
    }

    private fun runFullAutoSetupSilently(showDoneToast: Boolean = false) {
        lifecycleScope.launch {
            appendLog("Đang tự động cấu hình: ép vi-VN + bật Trợ năng + miễn tối ưu pin...")
            val res = LocalAdbManager.runFullAutoLocalization(this@MainActivity)
            res.onSuccess { out ->
                appendLog("Tự động hoàn tất: $out")
                AppPrefs.setOverlayEnabled(this@MainActivity, true)
                HyperOsTranslateAccessibilityService.refreshNow()
                updateAccessibilityUi()
                refreshDeviceAndPackages()
                refreshChecklist()
                if (showDoneToast) {
                    toast("Hoàn tất tự động! Đã ép Tiếng Việt (vi-VN), bật Lớp phủ dịch & chống tắt nền.")
                }
            }.onFailure { err ->
                appendLog("Lỗi tự động: ${err.message}")
                if (showDoneToast) toast(err.message ?: "Chưa thực hiện được tự động.")
            }
        }
    }

    private fun continueAfterNotifPermission() {
        val devOn = LocalAdbManager.isDeveloperOptionsEnabled(this)
        if (!devOn) {
            showSimpleGuideDialog(
                "Bước bắt buộc (1 lần duy nhất): Bật Tuỳ chọn nhà phát triển",
                "Android không cho ứng dụng tự bật mục này.\n\n" +
                    "• Bấm nút bên dưới để mở thẳng 'Giới thiệu điện thoại'.\n" +
                    "• Chạm liên tiếp 7 lần vào dòng 'Phiên bản OS' (OS version) cho tới khi thấy thông báo đã là nhà phát triển.\n" +
                    "• Quay lại app này và bấm nút Tự động thêm 1 lần nữa.",
                "Mở Giới thiệu điện thoại"
            ) {
                try {
                    startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
            return
        }

        // Start mDNS pairing service automatically BEFORE jumping to Developer Options
        AdbPairingService.start(this)
        AlertDialog.Builder(this)
            .setTitle("Ghép nối Gỡ lỗi không dây (1 lần duy nhất)")
            .setMessage(
                "App đã bật bộ tìm cổng ngầm. Bạn chọn 1 trong 2 cách:\n\n" +
                    "• Cách 1 (Nhanh nhất): Mở Gỡ lỗi không dây → chọn 'Ghép nối bằng mã' → vuốt thanh thông báo xuống bấm 'Nhập mã 6 số'.\n" +
                    "  (Mẹo HyperOS: nếu thông báo không hiện ô nhập mã, bấm 'Đổi kiểu TB' bên dưới → đổi Kiểu thông báo sang Android).\n\n" +
                    "• Cách 2 (Chắc chắn 100%): Mở app này dạng Cửa sổ nổi / Chia đôi màn hình cùng trang Gỡ lỗi không dây rồi bấm 'Nhập mã 6 số' bên dưới (cổng sẽ tự điền sẵn)."
            )
            .setPositiveButton("Mở Gỡ lỗi không dây") { _, _ -> openDevOptions() }
            .setNeutralButton("Nhập mã 6 số") { _, _ -> showManualPairingDialog() }
            .setNegativeButton("Đổi kiểu TB") { _, _ -> openNotificationSettings() }
            .show()
    }

    private fun beginWirelessPairingFlow() {
        if (!hasNotifPermission() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        continueAfterNotifPermission()
    }

    private fun smartOpenDevOptionsOrAboutPhone() {
        if (LocalAdbManager.isDeveloperOptionsEnabled(this)) {
            AdbPairingService.start(this)
            openDevOptions()
        } else {
            toast("Chạm 7 lần vào 'Phiên bản OS' để mở Tuỳ chọn nhà phát triển.")
            try {
                startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    private fun openDevOptions() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun openAppSettingsForBattery() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
            toast("Bật 'Tự khởi chạy' và chọn Pin → 'Không hạn chế'.")
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun openNotificationSettings() {
        try {
            startActivity(Intent(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS))
            toast("Trên HyperOS: vào Thông báo → Kiểu thông báo → chọn Android.")
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun showSimpleGuideDialog(
        title: String,
        message: String,
        positiveText: String,
        onPositive: () -> Unit
    ) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positiveText) { _, _ -> onPositive() }
            .setNegativeButton("Để sau", null)
            .show()
    }

    private fun showManualPairingDialog() {
        AdbPairingService.start(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etPort = EditText(this).apply {
            hint = "Cổng (5 số sau dấu : — tự điền nếu dò thấy)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            if (AdbPairingService.discoveredPort > 0) setText(AdbPairingService.discoveredPort.toString())
        }
        val etCode = EditText(this).apply {
            hint = "Nhập mã ghép nối 6 chữ số"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        layout.addView(etPort)
        layout.addView(etCode)

        val portWatcher: (String, Int) -> Unit = { _, port ->
            runOnUiThread {
                if (etPort.text.isNullOrBlank()) {
                    etPort.setText(port.toString())
                }
            }
        }
        AdbPairingService.addPortListener(portWatcher)

        val dlg = AlertDialog.Builder(this)
            .setTitle("Nhập mã ghép nối 6 số")
            .setView(layout)
            .setPositiveButton("Ghép nối & Tự Việt hoá") { _, _ ->
                val port = etPort.text.toString().trim().toIntOrNull() ?: AdbPairingService.discoveredPort
                val code = etCode.text.toString().trim().filter { it.isDigit() }
                if (port <= 0 || code.length != 6) {
                    toast("Cần nhập đúng cổng (5 số sau dấu :) và mã 6 số.")
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    appendLog("Đang ghép nối cổng $port...")
                    val pr = LocalAdbManager.pair(this@MainActivity, AdbPairingService.discoveredHost, port, code)
                    if (pr.isSuccess) {
                        appendLog("Ghép nối thành công! Đang tự động kết nối & ép vi-VN...")
                        val cr = LocalAdbManager.autoConnect(this@MainActivity, 9000L)
                        if (cr.isSuccess) {
                            runFullAutoSetupSilently(showDoneToast = true)
                        } else {
                            toast("Đã ghép nối! Hãy bật Gỡ lỗi không dây rồi bấm lại nút Tự động.")
                        }
                    } else {
                        appendLog("Lỗi ghép nối: ${pr.exceptionOrNull()?.message}")
                        toast(pr.exceptionOrNull()?.message ?: "Ghép nối thất bại.")
                    }
                }
            }
            .setNegativeButton("Huỷ", null)
            .create()

        dlg.setOnDismissListener {
            AdbPairingService.removePortListener(portWatcher)
        }
        dlg.show()
    }

    private fun setupOverlayTab() {
        binding.switchOverlayMaster.isChecked = AppPrefs.isOverlayEnabled(this)
        binding.switchOverlayMaster.setOnCheckedChangeListener { _, isChecked ->
            AppPrefs.setOverlayEnabled(this, isChecked)
            HyperOsTranslateAccessibilityService.refreshNow()
        }

        binding.switchAllApps.isChecked = AppPrefs.isTranslateAllApps(this)
        binding.switchAllApps.setOnCheckedChangeListener { _, isChecked ->
            AppPrefs.setTranslateAllApps(this, isChecked)
            HyperOsTranslateAccessibilityService.refreshNow()
        }

        when (AppPrefs.getTranslateMode(this)) {
            0 -> binding.rbModeBoth.isChecked = true
            1 -> binding.rbModeCnOnly.isChecked = true
            2 -> binding.rbModeEnOnly.isChecked = true
        }
        binding.rgTranslateMode.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.rbModeCnOnly -> 1
                R.id.rbModeEnOnly -> 2
                else -> 0
            }
            AppPrefs.setTranslateMode(this, mode)
            HyperOsTranslateAccessibilityService.refreshNow()
        }

        val currentAlpha = AppPrefs.getOverlayAlpha(this)
        binding.seekOverlayAlpha.progress = (currentAlpha - 190).coerceIn(0, 65)
        binding.tvAlphaValue.text = "Độ đục nền nhãn dịch: ${(currentAlpha * 100) / 255}%"
        binding.seekOverlayAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val alpha = 190 + progress
                binding.tvAlphaValue.text = "Độ đục nền nhãn dịch: ${(alpha * 100) / 255}%"
                AppPrefs.setOverlayAlpha(this@MainActivity, alpha)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                HyperOsTranslateAccessibilityService.refreshNow()
            }
        })

        binding.tvSystemPackagesList.text =
            "Gói hệ thống HyperOS 4 được theo dõi mặc định (${AppPrefs.DEFAULT_SYSTEM_PACKAGES.size} gói):\n" +
                AppPrefs.DEFAULT_SYSTEM_PACKAGES.joinToString(", ")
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
        val etDst = EditText(this).apply { hint = "Nghĩa Tiếng Việt hiển thị" }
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
                    HyperOsTranslateAccessibilityService.refreshNow()
                    toast("Đã thêm: $s → $d")
                }
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    private fun showImportDictDialog() {
        val etJson = EditText(this).apply {
            hint = "{\"设置\": \"Cài đặt\", \"HyperIsland\": \"Đảo thông minh\"}"
            minLines = 4
        }
        AlertDialog.Builder(this)
            .setTitle("Nhập JSON từ điển tuỳ chỉnh")
            .setView(etJson)
            .setPositiveButton("Nhập") { _, _ ->
                try {
                    val count = DictionaryRepository.importCustomJson(this, etJson.text.toString())
                    refreshDictList()
                    HyperOsTranslateAccessibilityService.refreshNow()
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
                binding.tvShizukuStatus.text = "Chưa ghép nối • Không cần Shizuku! Ghép nối Gỡ lỗi không dây đúng 1 lần duy nhất."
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

    private fun updateAccessibilityUi() {
        val running = HyperOsTranslateAccessibilityService.isRunning()
        binding.tvAccessibilityStatus.text = if (running) {
            "Đang hoạt động • Sẵn sàng dịch phủ giao diện HyperOS 4"
        } else {
            "Chưa bật • Sau khi ghép nối app sẽ tự bật, hoặc nhấn nút bên dưới"
        }
    }

    private fun refreshDeviceAndPackages() {
        lifecycleScope.launch {
            val info = LocalAdbManager.getDeviceHyperOsInfo(this@MainActivity)
            if (info.isNotEmpty()) {
                val osName = info["os"].orEmpty().ifBlank { "HyperOS" }
                val inc = info["inc"].orEmpty()
                val sysLocale = info["locale"].orEmpty()
                val region = info["region"].orEmpty()
                binding.tvDeviceSummary.text =
                    "${Build.MANUFACTURER} ${Build.MODEL} • $osName ($inc)\nAndroid ${Build.VERSION.RELEASE} • Vùng: $region • Locale: $sysLocale"
            }
            val installed = LocalAdbManager.getInstalledPackages(this@MainActivity)
            if (installed.isNotEmpty()) {
                bloatItems.forEach { item ->
                    item.isInstalled = installed.contains(item.packageName)
                    if (!item.isInstalled) item.isSelected = false
                }
                bloatAdapter.notifyDataSetChanged()
                updateDebloatButtonText()
            }
        }
    }

    private fun updateDebloatButtonText() {
        val count = bloatItems.count { it.isSelected && it.isInstalled }
        binding.btnRemoveSelectedBloat.text = "Gỡ đã chọn ($count)"
    }

    private fun appendLog(msg: String) {
        val cur = binding.tvCommandLog.text?.toString().orEmpty()
        binding.tvCommandLog.text = if (cur.isBlank()) "> $msg" else "$cur\n> $msg"
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
