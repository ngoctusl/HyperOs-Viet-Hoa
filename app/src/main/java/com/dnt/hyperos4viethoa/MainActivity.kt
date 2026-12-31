package com.dnt.hyperos4viethoa

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.dnt.hyperos4viethoa.data.AppPrefs
import com.dnt.hyperos4viethoa.data.BloatwareCatalog
import com.dnt.hyperos4viethoa.data.BloatwareItem
import com.dnt.hyperos4viethoa.data.DictionaryRepository
import com.dnt.hyperos4viethoa.databinding.ActivityMainBinding
import com.dnt.hyperos4viethoa.shizuku.ShizukuAutoInstaller
import com.dnt.hyperos4viethoa.shizuku.ShizukuManager
import com.dnt.hyperos4viethoa.shizuku.ShizukuStatus
import com.dnt.hyperos4viethoa.translate.HyperOsTranslateAccessibilityService
import com.dnt.hyperos4viethoa.ui.BloatwareAdapter
import com.dnt.hyperos4viethoa.ui.DictAdapter
import com.dnt.hyperos4viethoa.updater.InAppUpdater
import com.dnt.hyperos4viethoa.updater.ReleaseInfo
import com.dnt.hyperos4viethoa.updater.UpdateCheckResult
import java.io.File
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dictAdapter: DictAdapter
    private lateinit var bloatAdapter: BloatwareAdapter
    private val bloatItems: MutableList<BloatwareItem> = BloatwareCatalog.getCatalog().toMutableList()
    private var pendingRelease: ReleaseInfo? = null
    private var downloadedApkFile: File? = null
    private var isDownloadingShizuku = false
    private var autoEnabledOnce = false

    private val shizukuListener: (ShizukuStatus) -> Unit = { status ->
        runOnUiThread {
            updateShizukuUi(status)
            if (status == ShizukuStatus.READY) {
                refreshDeviceAndPackages()
                if (!autoEnabledOnce && !HyperOsTranslateAccessibilityService.isRunning()) {
                    autoEnabledOnce = true
                    lifecycleScope.launch {
                        ShizukuManager.enableAccessibilityAndWhitelist()
                        updateAccessibilityUi()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        DictionaryRepository.ensureLoaded(this)
        ShizukuManager.init()

        setupBottomNav()
        setupOverviewTab()
        setupOverlayTab()
        setupDictionaryTab()
        setupDebloatTab()
        setupUpdaterUi()
        checkForUpdates(autoDownload = AppPrefs.isAutoDownloadUpdateEnabled(this), silentIfUpToDate = true)

        ShizukuManager.addStatusListener(shizukuListener)
    }

    override fun onResume() {
        super.onResume()
        updateAccessibilityUi()
        if (ShizukuManager.isBinderAlive() && ShizukuManager.hasPermission()) { ShizukuManager.bindServiceIfNeeded() }
        updateShizukuUi(ShizukuManager.getStatus())
    }

    override fun onDestroy() {
        ShizukuManager.removeStatusListener(shizukuListener)
        super.onDestroy()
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
            runOneTapAutoPilot()
        }

        binding.btnShizukuAction.setOnClickListener {
            handleSmartShizukuAction()
        }

        binding.btnApplyViLocale.setOnClickListener {
            lifecycleScope.launch {
                appendLog("Đang ép system_locales = vi-VN qua Shizuku...")
                val res = ShizukuManager.applyVietnameseLocale()
                res.onSuccess { out ->
                    appendLog("Thành công: $out")
                    toast("Đã ép Tiếng Việt (vi-VN)! Hãy khởi động lại máy hoặc mở lại các app để áp dụng.")
                    refreshDeviceAndPackages()
                }.onFailure { err ->
                    appendLog("Lỗi: ${err.message}")
                    toast(err.message ?: "Không thể chạy lệnh Shizuku")
                }
            }
        }

        binding.btnRestoreEnLocale.setOnClickListener {
            lifecycleScope.launch {
                val res = ShizukuManager.restoreLocale("en-US")
                res.onSuccess { out ->
                    appendLog("Khôi phục en-US: $out")
                    toast("Đã chuyển lại tiếng Anh (en-US).")
                    refreshDeviceAndPackages()
                }.onFailure { err ->
                    toast(err.message ?: "Lỗi Shizuku")
                }
            }
        }

        binding.btnOpenAccessibility.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                toast("Vào Cài đặt > Cài đặt bổ sung > Trợ năng > Ứng dụng đã tải xuống để bật.")
            }
        }

        binding.btnOpenDevOptions.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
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
                    val res = ShizukuManager.restorePackage(item.packageName)
                    res.onSuccess { out ->
                        appendLog("Khôi phục ${item.packageName}: $out")
                        toast("Đã khôi phục ${item.title}")
                        refreshDeviceAndPackages()
                    }.onFailure { err ->
                        toast(err.message ?: "Lỗi Shizuku")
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
                .setMessage("Thao tác dùng lệnh pm uninstall -k --user 0 (chỉ ẩn cho người dùng hiện tại, an toàn tuyệt đối và có thể khôi phục 1 chạm bất cứ lúc nào).")
                .setPositiveButton("Gỡ ngay") { _, _ ->
                    lifecycleScope.launch {
                        var ok = 0
                        for (item in targets) {
                            val r = ShizukuManager.uninstallForUser0(item.packageName)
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

    private fun updateShizukuUi(status: ShizukuStatus) {
        val shizukuInstalled = ShizukuAutoInstaller.isInstalled(this)
        when (status) {
            ShizukuStatus.NOT_RUNNING -> {
                if (!shizukuInstalled) {
                    binding.tvShizukuStatus.text = "Chưa cài Shizuku • Bấm nút bên dưới để tự tải & cài đặt ngay (không cần tìm link). Lưu ý: Lớp phủ dịch Cài đặt vẫn chạy được ngay mà không cần Shizuku."
                    binding.btnShizukuAction.text = "Tự tải & Cài Shizuku"
                    binding.btnAutoPilot.text = "Bước 1: Tự tải & Cài Shizuku ngay"
                } else {
                    binding.tvShizukuStatus.text = "Đã cài Shizuku nhưng chưa bật • Mở Shizuku rồi ghép nối Gỡ lỗi không dây."
                    binding.btnShizukuAction.text = "Mở Shizuku"
                    binding.btnAutoPilot.text = "Mở Shizuku để kích hoạt"
                }
            }
            ShizukuStatus.NO_PERMISSION -> {
                binding.tvShizukuStatus.text = "Shizuku đang chạy • Bấm cấp quyền để app tự động Việt hoá."
                binding.btnShizukuAction.text = "Cấp quyền Shizuku"
                binding.btnAutoPilot.text = "Cấp quyền Shizuku & Tự Việt hoá"
            }
            ShizukuStatus.CONNECTING -> {
                binding.tvShizukuStatus.text = "Đang tự động kết nối cầu nối Shell Shizuku..."
                binding.btnShizukuAction.text = "Kết nối lại"
                binding.btnAutoPilot.text = "Đang kết nối Shizuku..."
            }
            ShizukuStatus.READY -> {
                binding.tvShizukuStatus.text = "Sẵn sàng (Quyền ADB Shell UID 2000) • Tự động hoá hoàn toàn"
                binding.btnShizukuAction.text = "Đã kết nối"
                binding.btnAutoPilot.text = "Việt Hoá Toàn Bộ HyperOS 4 (1 Chạm)"
            }
        }
    }

    private fun updateAccessibilityUi() {
        val running = HyperOsTranslateAccessibilityService.isRunning()
        binding.tvAccessibilityStatus.text = if (running) {
            "Đang hoạt động • Sẵn sàng dịch phủ giao diện HyperOS 4"
        } else {
            "Chưa bật • Nhấn nút bên dưới để cấp quyền Trợ năng"
        }
    }

    private fun refreshDeviceAndPackages() {
        lifecycleScope.launch {
            val info = ShizukuManager.getDeviceHyperOsInfo()
            if (info.isNotEmpty()) {
                val osName = info["os"].orEmpty().ifBlank { "HyperOS" }
                val inc = info["inc"].orEmpty()
                val sysLocale = info["locale"].orEmpty()
                val region = info["region"].orEmpty()
                binding.tvDeviceSummary.text =
                    "${Build.MANUFACTURER} ${Build.MODEL} • $osName ($inc)\nAndroid ${Build.VERSION.RELEASE} • Vùng: $region • Locale: $sysLocale"
            }
            val installed = ShizukuManager.getInstalledPackages()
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
                    toast("Hãy cấp quyền 'Cài đặt ứng dụng không xác định' cho app rồi bấm Cập nhật ngay lần nữa.")
                }
            } else {
                val rel = pendingRelease
                if (rel != null) {
                    startDownloadUpdate(rel)
                }
            }
        }
    }

    private fun checkForUpdates(autoDownload: Boolean, silentIfUpToDate: Boolean) {
        lifecycleScope.launch {
            if (!silentIfUpToDate) {
                binding.tvUpdateStatus.text = "Đang kiểm tra bản cập nhật mới..."
            }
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
                        binding.tvUpdateStatus.text = "Đã tải sẵn bản mới ${res.release.versionDisplay}. Bấm 'Cập nhật ngay' để cài đặt."
                        binding.btnInstallUpdate.text = "Cập nhật ngay"
                        binding.btnInstallUpdate.visibility = View.VISIBLE
                        binding.progressUpdate.visibility = View.GONE
                    } else if (autoDownload) {
                        startDownloadUpdate(res.release)
                    } else {
                        binding.tvUpdateStatus.text = "Có bản mới ${res.release.versionDisplay}. Bấm 'Tải & Cập nhật' để nâng cấp."
                        binding.btnInstallUpdate.text = "Tải & Cập nhật"
                        binding.btnInstallUpdate.visibility = View.VISIBLE
                    }
                }
                is UpdateCheckResult.Error -> {
                    if (!silentIfUpToDate) {
                        binding.tvUpdateStatus.text = res.message
                    } else {
                        binding.tvUpdateStatus.text = "Phiên bản hiện tại: v${BuildConfig.VERSION_NAME}"
                    }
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
                binding.tvUpdateStatus.text = "Đã tải xong ${release.versionDisplay}! Bấm 'Cập nhật ngay' để cài đặt."
                binding.btnInstallUpdate.text = "Cập nhật ngay"
                binding.btnInstallUpdate.visibility = View.VISIBLE
                toast("Đã tải xong bản cập nhật ${release.versionDisplay}. Bấm Cập nhật ngay!")
            }.onFailure { err ->
                binding.progressUpdate.visibility = View.GONE
                binding.tvUpdateStatus.text = "Tải bản cập nhật thất bại: ${err.message}"
                binding.btnInstallUpdate.text = "Thử tải lại"
                binding.btnInstallUpdate.visibility = View.VISIBLE
            }
        }
    }


    private fun handleSmartShizukuAction() {
        if (!ShizukuAutoInstaller.isInstalled(this)) {
            startAutoDownloadShizuku()
            return
        }
        val status = ShizukuManager.getStatus()
        if (status == ShizukuStatus.NOT_RUNNING) {
            val launch = packageManager.getLaunchIntentForPackage(ShizukuAutoInstaller.SHIZUKU_PKG)
            if (launch != null) {
                startActivity(launch)
                toast("Trong Shizuku: chọn Ghép nối qua Gỡ lỗi không dây rồi bấm Bắt đầu.")
            } else {
                startAutoDownloadShizuku()
            }
        } else {
            ShizukuManager.requestPermissionOrBind()
        }
    }

    private fun runOneTapAutoPilot() {
        val status = ShizukuManager.getStatus()
        when (status) {
            ShizukuStatus.NOT_RUNNING -> {
                if (!ShizukuAutoInstaller.isInstalled(this)) {
                    startAutoDownloadShizuku()
                } else {
                    // If Accessibility isn't on yet, remind user they can also enable overlay immediately
                    handleSmartShizukuAction()
                }
            }
            ShizukuStatus.NO_PERMISSION, ShizukuStatus.CONNECTING -> {
                ShizukuManager.requestPermissionOrBind()
            }
            ShizukuStatus.READY -> {
                lifecycleScope.launch {
                    appendLog("Đang chạy Việt Hoá Tự Động 1 Chạm (vi-VN + tự bật Trợ năng + chống tắt nền)...")
                    val res = ShizukuManager.runFullAutoLocalization()
                    res.onSuccess { out ->
                        appendLog("Hoàn tất tự động: $out")
                        AppPrefs.setOverlayEnabled(this@MainActivity, true)
                        HyperOsTranslateAccessibilityService.refreshNow()
                        updateAccessibilityUi()
                        refreshDeviceAndPackages()
                        toast("Xong! Đã ép Tiếng Việt (vi-VN) và tự bật Lớp phủ dịch HyperOS 4.")
                    }.onFailure { err ->
                        appendLog("Lỗi tự động: ${err.message}")
                        toast(err.message ?: "Không thể chạy tự động qua Shizuku")
                    }
                }
            }
        }
    }

    private fun startAutoDownloadShizuku() {
        if (isDownloadingShizuku) {
            toast("Đang tải Shizuku, vui lòng đợi giây lát...")
            return
        }
        isDownloadingShizuku = true
        binding.progressShizukuDownload.visibility = View.VISIBLE
        binding.progressShizukuDownload.progress = 0
        binding.btnAutoPilot.text = "Đang tải Shizuku chính chủ..."
        binding.btnShizukuAction.isEnabled = false
        appendLog("Đang tự động tải Shizuku chính chủ...")

        lifecycleScope.launch {
            val res = ShizukuAutoInstaller.downloadLatestShizukuApk(this@MainActivity) { pct ->
                runOnUiThread {
                    binding.progressShizukuDownload.progress = pct
                    binding.btnAutoPilot.text = "Đang tải Shizuku ($pct%)..."
                }
            }
            isDownloadingShizuku = false
            binding.progressShizukuDownload.visibility = View.GONE
            binding.btnShizukuAction.isEnabled = true

            res.onSuccess { apkFile ->
                appendLog("Đã tải xong Shizuku, đang mở trình cài đặt...")
                val started = ShizukuAutoInstaller.installShizukuApk(this@MainActivity, apkFile)
                if (!started) {
                    toast("Hãy bật quyền 'Cài đặt ứng dụng không xác định' cho app rồi bấm lại để cài Shizuku.")
                } else {
                    toast("Bấm Cài đặt để cài Shizuku, sau đó mở lại app này!")
                }
                updateShizukuUi(ShizukuManager.getStatus())
            }.onFailure { err ->
                appendLog("Lỗi tải Shizuku: ${err.message}")
                toast("Không tải được Shizuku: ${err.message}")
                updateShizukuUi(ShizukuManager.getStatus())
            }
        }
    }

}
