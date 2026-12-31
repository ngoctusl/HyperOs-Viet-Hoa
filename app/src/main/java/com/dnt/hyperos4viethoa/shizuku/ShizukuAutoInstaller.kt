package com.dnt.hyperos4viethoa.shizuku

import android.content.Context
import android.content.pm.PackageManager
import com.dnt.hyperos4viethoa.BuildConfig
import com.dnt.hyperos4viethoa.updater.InAppUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object ShizukuAutoInstaller {
    const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    private const val SHIZUKU_RELEASE_API =
        "https://api.github.com/repos/RikkaApps/Shizuku/releases/latest"

    fun isInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    suspend fun downloadLatestShizukuApk(
        context: Context,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        var metaConn: HttpURLConnection? = null
        var dlConn: HttpURLConnection? = null
        try {
            metaConn = (URL(SHIZUKU_RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 12000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "HyperOS4-VietHoa-DNT/${BuildConfig.VERSION_NAME}")
            }
            if (metaConn.responseCode != 200) {
                return@withContext Result.failure(IllegalStateException("Không tải được thông tin Shizuku (mã ${metaConn.responseCode})."))
            }
            val body = metaConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val assets = json.optJSONArray("assets")
            var apkUrl = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.optJSONObject(i) ?: continue
                    val name = item.optString("name", "")
                    val url = item.optString("browser_download_url", "")
                    if (name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()) {
                        apkUrl = url
                        break
                    }
                }
            }
            if (apkUrl.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Không tìm thấy tệp cài đặt Shizuku."))
            }

            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val target = File(dir, "shizuku_official_latest.apk")
            val tmp = File(dir, "shizuku_official_latest.apk.part")

            dlConn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", "HyperOS4-VietHoa-DNT/${BuildConfig.VERSION_NAME}")
            }
            if (dlConn.responseCode !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Tải Shizuku thất bại (mã ${dlConn.responseCode})."))
            }

            val total = dlConn.contentLengthLong
            var downloaded = 0L
            var lastPct = -1

            dlConn.inputStream.use { input ->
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
            metaConn?.disconnect()
            dlConn?.disconnect()
        }
    }

    fun installShizukuApk(context: Context, apkFile: File): Boolean {
        return InAppUpdater.installApk(context, apkFile)
    }
}
