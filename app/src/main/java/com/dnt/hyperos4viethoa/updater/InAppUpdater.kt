package com.dnt.hyperos4viethoa.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.dnt.hyperos4viethoa.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val tagName: String,
    val versionDisplay: String,
    val apkUrl: String,
    val releaseNotes: String
)

sealed class UpdateCheckResult {
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class UpdateAvailable(val release: ReleaseInfo, val downloadedApk: File?) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

object InAppUpdater {
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/ngoctusl/HyperOs-Viet-Hoa/releases/latest"

    suspend fun checkLatestRelease(context: Context): UpdateCheckResult = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 12000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "HyperOS4-VietHoa-DNT/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code != 200) {
                return@withContext UpdateCheckResult.Error("Không kiểm tra được máy chủ cập nhật (mã $code).")
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            val notes = json.optString("body", "").trim()
            val assets = json.optJSONArray("assets")

            var apkUrl = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.optJSONObject(i) ?: continue
                    val name = item.optString("name", "")
                    val dl = item.optString("browser_download_url", "")
                    if (name.endsWith(".apk", ignoreCase = true) && dl.isNotBlank()) {
                        apkUrl = dl
                        break
                    }
                }
            }

            if (tag.isBlank() || apkUrl.isBlank()) {
                return@withContext UpdateCheckResult.UpToDate(BuildConfig.VERSION_NAME)
            }

            val remoteVer = extractSemver(tag)
            if (isNewerVersion(remoteVer, BuildConfig.VERSION_NAME)) {
                val cached = getTargetApkFile(context, tag)
                val readyFile = if (cached.exists() && cached.length() > 100_000L) cached else null
                UpdateCheckResult.UpdateAvailable(
                    ReleaseInfo(
                        tagName = tag,
                        versionDisplay = "v$remoteVer",
                        apkUrl = apkUrl,
                        releaseNotes = notes
                    ),
                    readyFile
                )
            } else {
                UpdateCheckResult.UpToDate(BuildConfig.VERSION_NAME)
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error("Không có kết nối mạng hoặc lỗi kiểm tra cập nhật.")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Clean older cached APKs
            dir.listFiles()?.forEach { old ->
                if (old.name != safeFileName(release.tagName)) {
                    old.delete()
                }
            }
            val target = getTargetApkFile(context, release.tagName)
            val tmp = File(dir, "${safeFileName(release.tagName)}.part")

            conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", "HyperOS4-VietHoa-DNT/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Tải gói cài đặt thất bại (mã $code)."))
            }

            val total = conn.contentLengthLong
            var downloaded = 0L
            var lastPct = -1

            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            onProgress(100)
            Result.success(target)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    fun installApk(context: Context, apkFile: File): Boolean {
        if (!apkFile.exists()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            return false
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true
    }

    private fun getTargetApkFile(context: Context, tagName: String): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        return File(dir, safeFileName(tagName))
    }

    private fun safeFileName(tagName: String): String {
        val clean = tagName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return "hyperos4_viethoa_$clean.apk"
    }

    private fun extractSemver(tag: String): String {
        val m = Regex("""(\d+\.\d+\.\d+)""").find(tag)
        return m?.groupValues?.get(1) ?: tag.removePrefix("v").substringBefore("-")
    }

    private fun isNewerVersion(remote: String, local: String): Boolean {
        val rParts = remote.split(".").mapNotNull { it.toIntOrNull() }
        val lParts = local.split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val rv = rParts.getOrElse(i) { 0 }
            val lv = lParts.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }
}
