package com.dnt.hyperos4viethoa.theme

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.dnt.hyperos4viethoa.data.DictionaryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class ThemeModeOption {
    BOTH,
    DARK_ONLY,
    LIGHT_ONLY
}

data class ThemeBuildResult(
    val cacheFile: File,
    val publicDisplayPath: String,
    val totalStringsMatched: Int,
    val moduleStats: Map<String, Int>,
    val sizeKb: Long
)

object HyperOsThemeBuilder {

    private val TARGET_MODULES = listOf(
        "com.android.settings",
        "com.android.systemui",
        "com.miui.home",
        "com.miui.securitycenter",
        "framework-res",
        "framework-miui-res"
    )

    /**
     * Curated verified AOSP + HyperOS/MIUI string keys for com.android.settings
     * merged with live resources.arsc extraction from the user's exact ROM.
     */
    private val SETTINGS_FALLBACK_KEYS = linkedMapOf(
        "settings_label" to "Cài đặt",
        "settings_label_launcher" to "Cài đặt",
        "search_settings" to "Tìm kiếm trong Cài đặt",
        "my_device" to "Thiết bị của tôi",
        "about_settings" to "Thiết bị của tôi",
        "wifi_settings" to "Wi-Fi",
        "wifi_settings_title" to "Wi-Fi",
        "bluetooth_settings" to "Bluetooth",
        "bluetooth_settings_title" to "Bluetooth",
        "mobile_network_settings" to "Mạng di động",
        "sim_and_network_settings" to "Thẻ SIM & mạng di động",
        "tether_settings_title_all" to "Điểm phát sóng di động",
        "wifi_tether_checkbox_text" to "Điểm phát sóng di động",
        "more_connectivity_options" to "Tùy chọn kết nối khác",
        "connection_and_sharing" to "Kết nối & chia sẻ",
        "personalization_settings" to "Cá nhân hóa",
        "lock_screen_settings" to "Màn hình khóa",
        "keyguard_settings" to "Màn hình khóa",
        "display_settings" to "Hiển thị & độ sáng",
        "display_settings_title" to "Hiển thị & độ sáng",
        "sound_settings" to "Âm thanh & rung",
        "sound_and_vibrate_settings" to "Âm thanh & rung",
        "notifications_title" to "Thông báo & thanh trạng thái",
        "status_bar_title" to "Thông báo & Trung tâm điều khiển",
        "home_screen_settings" to "Màn hình chính",
        "wallpaper_settings_title" to "Hình nền",
        "security_settings_title" to "Vân tay, khuôn mặt & khóa màn hình",
        "privacy_settings" to "Quyền riêng tư & bảo mật",
        "battery_settings" to "Pin",
        "power_usage_summary_title" to "Pin",
        "applications_settings" to "Ứng dụng",
        "app_manager_title" to "Ứng dụng",
        "additional_settings" to "Cài đặt bổ sung",
        "other_advanced_settings" to "Cài đặt bổ sung",
        "accounts_and_sync" to "Tài khoản & đồng bộ",
        "sync_settings" to "Tài khoản & đồng bộ",
        "development_settings_title" to "Tùy chọn nhà phát triển",
        "wireless_debugging_title" to "Gỡ lỗi không dây",
        "enable_adb" to "Gỡ lỗi USB",
        "accessibility_settings" to "Trợ năng",
        "language_settings" to "Ngôn ngữ & nhập liệu",
        "date_and_time_settings_title" to "Ngày & giờ",
        "region_settings" to "Khu vực",
        "gesture_shortcuts" to "Lối tắt cử chỉ",
        "one_handed_mode" to "Chế độ một tay",
        "quick_ball_title" to "Phím ảo Quick ball",
        "backup_and_reset_title" to "Sao lưu và khôi phục",
        "master_clear_title" to "Đặt lại về dữ liệu gốc",
        "full_screen_display" to "Hiển thị toàn màn hình",
        "memory_extension" to "Mở rộng bộ nhớ",
        "floating_windows" to "Cửa sổ nổi",
        "second_space" to "Không gian thứ hai",
        "system_update_settings_list_item_title" to "Cập nhật hệ thống",
        "storage_settings" to "Bộ nhớ",
        "dark_mode_title" to "Chế độ tối",
        "light_mode_title" to "Chế độ sáng",
        "screen_refresh_rate" to "Tốc độ làm mới",
        "airplane_mode" to "Chế độ máy bay"
    )

    suspend fun buildNativeMtz(
        context: Context,
        mode: ThemeModeOption
    ): Result<ThemeBuildResult> = withContext(Dispatchers.IO) {
        try {
            DictionaryRepository.ensureLoaded(context)
            val moduleXmlMap = LinkedHashMap<String, String>()
            val stats = LinkedHashMap<String, Int>()
            var totalMatched = 0

            for (pkg in TARGET_MODULES) {
                val extracted = ArscStringExtractor.extractStringsFromPackage(context, pkg)
                val localized = LinkedHashMap<String, String>()

                // Match live ROM keys against offline Vietnamese dictionary
                for ((key, rawVal) in extracted) {
                    val vi = DictionaryRepository.translate(rawVal, 0)
                    if (vi != null && !vi.equals(rawVal, ignoreCase = true)) {
                        localized[key] = vi
                    }
                }

                // Merge curated verified fallback keys for com.android.settings
                if (pkg == "com.android.settings") {
                    for ((k, v) in SETTINGS_FALLBACK_KEYS) {
                        if (!localized.containsKey(k)) {
                            localized[k] = v
                        }
                    }
                }

                if (localized.isNotEmpty()) {
                    moduleXmlMap[pkg] = buildThemeValuesXml(localized)
                    stats[pkg] = localized.size
                    totalMatched += localized.size
                }
            }

            val outDir = File(context.cacheDir, "themes").apply { mkdirs() }
            val outFile = File(outDir, "HyperOS4-VietHoa-DNT.mtz")
            writeMtzFile(outFile, moduleXmlMap, mode)

            val publicPath = saveToDownloads(context, outFile, "HyperOS4-VietHoa-DNT.mtz")
            Result.success(
                ThemeBuildResult(
                    cacheFile = outFile,
                    publicDisplayPath = publicPath,
                    totalStringsMatched = totalMatched,
                    moduleStats = stats,
                    sizeKb = (outFile.length() / 1024L).coerceAtLeast(1L)
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Inject Vietnamese theme_values.xml into any user-supplied .mtz file
     * without touching icons, wallpapers, or SoftGlass drawables.
     */
    suspend fun injectIntoExistingMtz(
        context: Context,
        inputUri: Uri,
        mode: ThemeModeOption
    ): Result<ThemeBuildResult> = withContext(Dispatchers.IO) {
        try {
            DictionaryRepository.ensureLoaded(context)
            val moduleXmlMap = LinkedHashMap<String, String>()
            val stats = LinkedHashMap<String, Int>()
            var totalMatched = 0

            for (pkg in TARGET_MODULES) {
                val extracted = ArscStringExtractor.extractStringsFromPackage(context, pkg)
                val localized = LinkedHashMap<String, String>()
                for ((key, rawVal) in extracted) {
                    val vi = DictionaryRepository.translate(rawVal, 0)
                    if (vi != null && !vi.equals(rawVal, ignoreCase = true)) {
                        localized[key] = vi
                    }
                }
                if (pkg == "com.android.settings") {
                    for ((k, v) in SETTINGS_FALLBACK_KEYS) {
                        if (!localized.containsKey(k)) localized[k] = v
                    }
                }
                if (localized.isNotEmpty()) {
                    moduleXmlMap[pkg] = buildThemeValuesXml(localized)
                    stats[pkg] = localized.size
                    totalMatched += localized.size
                }
            }

            val outDir = File(context.cacheDir, "themes").apply { mkdirs() }
            val outFile = File(outDir, "HyperOS4-VietHoa-Custom.mtz")
            val handledModules = HashSet<String>()

            context.contentResolver.openInputStream(inputUri)?.use { input ->
                ZipInputStream(input).use { zis ->
                    ZipOutputStream(FileOutputStream(outFile)).use { zos ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            val name = entry.name
                            val entryBytes = zis.readBytes()
                            val injectXml = moduleXmlMap[name]
                            if (injectXml != null) {
                                val mergedZip = mergeModuleZip(entryBytes, injectXml, mode)
                                zos.putNextEntry(ZipEntry(name))
                                zos.write(mergedZip)
                                zos.closeEntry()
                                handledModules.add(name)
                            } else {
                                zos.putNextEntry(ZipEntry(name))
                                zos.write(entryBytes)
                                zos.closeEntry()
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                        // Append any target modules not already present in the source .mtz
                        for ((modName, xml) in moduleXmlMap) {
                            if (!handledModules.contains(modName)) {
                                zos.putNextEntry(ZipEntry(modName))
                                zos.write(createModuleZipBytes(xml, mode))
                                zos.closeEntry()
                            }
                        }
                    }
                }
            } ?: return@withContext Result.failure(IllegalStateException("Không đọc được file .mtz đã chọn."))

            val publicPath = saveToDownloads(context, outFile, "HyperOS4-VietHoa-Custom.mtz")
            Result.success(
                ThemeBuildResult(
                    cacheFile = outFile,
                    publicDisplayPath = publicPath,
                    totalStringsMatched = totalMatched,
                    moduleStats = stats,
                    sizeKb = (outFile.length() / 1024L).coerceAtLeast(1L)
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun writeMtzFile(
        outFile: File,
        moduleXmlMap: Map<String, String>,
        mode: ThemeModeOption
    ) {
        val descXml = """<?xml version="1.0" encoding="utf-8"?>
<MIUI-Theme>
    <title>HyperOS 4 Việt Hoá - DNT</title>
    <designer>DNT</designer>
    <author>DNT</author>
    <version>2.0</version>
    <uiVersion>15</uiVersion>
    <description>Gói Việt hoá gốc HyperOS 4 (siêu nhẹ, chỉ đổi ngôn ngữ, giữ nguyên kính mờ và giao diện gốc)</description>
</MIUI-Theme>
"""
        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            zos.putNextEntry(ZipEntry("description.xml"))
            zos.write(descXml.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            for ((pkg, xml) in moduleXmlMap) {
                zos.putNextEntry(ZipEntry(pkg))
                zos.write(createModuleZipBytes(xml, mode))
                zos.closeEntry()
            }
        }
    }

    private fun createModuleZipBytes(xmlContent: String, mode: ThemeModeOption): ByteArray {
        val baos = ByteArrayOutputStream()
        val xmlBytes = xmlContent.toByteArray(StandardCharsets.UTF_8)
        ZipOutputStream(baos).use { zos ->
            if (mode == ThemeModeOption.BOTH || mode == ThemeModeOption.LIGHT_ONLY) {
                zos.putNextEntry(ZipEntry("theme_values.xml"))
                zos.write(xmlBytes)
                zos.closeEntry()
            }
            if (mode == ThemeModeOption.BOTH || mode == ThemeModeOption.DARK_ONLY) {
                zos.putNextEntry(ZipEntry("nightmode/theme_values.xml"))
                zos.write(xmlBytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun mergeModuleZip(existingZip: ByteArray, xmlContent: String, mode: ThemeModeOption): ByteArray {
        val baos = ByteArrayOutputStream()
        val xmlBytes = xmlContent.toByteArray(StandardCharsets.UTF_8)
        val replaceLight = mode == ThemeModeOption.BOTH || mode == ThemeModeOption.LIGHT_ONLY
        val replaceDark = mode == ThemeModeOption.BOTH || mode == ThemeModeOption.DARK_ONLY

        ZipOutputStream(baos).use { zos ->
            try {
                ZipInputStream(existingZip.inputStream()).use { zis ->
                    var e = zis.nextEntry
                    while (e != null) {
                        val n = e.name
                        val b = zis.readBytes()
                        if ((n == "theme_values.xml" && replaceLight) ||
                            (n == "nightmode/theme_values.xml" && replaceDark)
                        ) {
                            // Will be replaced with localized version below
                        } else {
                            zos.putNextEntry(ZipEntry(n))
                            zos.write(b)
                            zos.closeEntry()
                        }
                        zis.closeEntry()
                        e = zis.nextEntry
                    }
                }
            } catch (_: Throwable) {
            }
            if (replaceLight) {
                zos.putNextEntry(ZipEntry("theme_values.xml"))
                zos.write(xmlBytes)
                zos.closeEntry()
            }
            if (replaceDark) {
                zos.putNextEntry(ZipEntry("nightmode/theme_values.xml"))
                zos.write(xmlBytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun buildThemeValuesXml(entries: Map<String, String>): String {
        val sb = StringBuilder(entries.size * 64)
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        sb.append("<MIUI_Theme_Values>\n")
        for ((k, v) in entries) {
            sb.append("    <string name=\"")
                .append(escapeXml(k))
                .append("\">")
                .append(escapeXml(v))
                .append("</string>\n")
        }
        sb.append("</MIUI_Theme_Values>\n")
        return sb.toString()
    }

    private fun escapeXml(s: String): String = buildString(s.length + 8) {
        for (ch in s) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("\\'")
                else -> append(ch)
            }
        }
    }

    private fun saveToDownloads(context: Context, sourceFile: File, fileName: String): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                // Delete existing duplicate in Downloads if owned by us
                try {
                    resolver.delete(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                        arrayOf(fileName)
                    )
                } catch (_: Throwable) {
                }
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/HyperOS4-VietHoa")
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        sourceFile.inputStream().use { it.copyTo(out) }
                    }
                    return "Download/HyperOS4-VietHoa/$fileName"
                }
            }
            sourceFile.absolutePath
        } catch (_: Throwable) {
            sourceFile.absolutePath
        }
    }
}
