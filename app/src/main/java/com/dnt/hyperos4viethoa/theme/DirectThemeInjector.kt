package com.dnt.hyperos4viethoa.theme

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.dnt.hyperos4viethoa.adb.LocalAdbManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

data class ThemeInjectResult(
    val injectedToThemeManager: Boolean,
    val needsFreeThemeDownload: Boolean,
    val targetThemeTitle: String,
    val totalStrings: Int,
    val mtzPath: String,
    val diagnosticLog: String
)

/**
 * Applies our freshly generated HyperOS 4 Vietnamese .mtz directly via Xiaomi Theme Manager's
 * exported ApplyThemeForScreenshot activity (same mechanism as MTZ Tester), launched from the
 * FOREGROUND Activity so HyperOS does NOT block it with "unknown error code -50", then locks
 * anti-reset via built-in Wireless ADB (UID 2000).
 */
object DirectThemeInjector {

    private const val OLD_CUSTOM_ID = "dnt_viethoa_hyperos4"
    private const val TM_PKG = "com.android.thememanager"
    private const val TM_APPLY_ACT = "com.android.thememanager.ApplyThemeForScreenshot"
    private const val TM_THEME_DIR = "/storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme"
    private const val TM_DATA = "$TM_THEME_DIR/.data"
    private const val TM_MTZ_DEST = "$TM_THEME_DIR/HyperOS4-VietHoa-DNT.mtz"

    suspend fun buildAndInjectOneTap(
        context: Context,
        mode: ThemeModeOption = ThemeModeOption.BOTH
    ): Result<ThemeInjectResult> = withContext(Dispatchers.IO) {
        try {
            // 1. Build fresh native .mtz from this device's exact resources.arsc
            val buildRes = HyperOsThemeBuilder.buildNativeMtz(context, mode)
            if (buildRes.isFailure) {
                return@withContext Result.failure(buildRes.exceptionOrNull() ?: IllegalStateException("Lỗi tạo gói Theme"))
            }
            val built = buildRes.getOrThrow()

            val stageDir = File(context.externalCacheDir ?: context.cacheDir, "dnt_theme_stage").apply {
                deleteRecursively()
                mkdirs()
            }
            val stagedMtz = File(stageDir, "HyperOS4-VietHoa-DNT.mtz")
            built.cacheFile.copyTo(stagedMtz, overwrite = true)
            val copyLog = File(stageDir, "stage_copy.txt")

            // 2. Copy .mtz via ADB into com.android.thememanager/files/MIUI/theme/ so Theme Manager can read it natively
            val copyScript = File(stageDir, "stage_mtz.sh")
            copyScript.writeText(
                "#!/system/bin/sh\n" +
                    "exec > '${copyLog.absolutePath}' 2>&1\n" +
                    "rm -f '$TM_DATA/meta/theme/$OLD_CUSTOM_ID.mrm' '$TM_DATA/content/theme/$OLD_CUSTOM_ID.mrc' '$TM_DATA/rights/theme/$OLD_CUSTOM_ID.mra' 2>/dev/null || true\n" +
                    "mkdir -p '$TM_THEME_DIR'\n" +
                    "cp -f '${stagedMtz.absolutePath}' '$TM_MTZ_DEST'\n" +
                    "chmod 644 '$TM_MTZ_DEST' 2>/dev/null || true\n" +
                    "ls -la '$TM_MTZ_DEST'\n" +
                    "echo STAGE_OK\n",
                StandardCharsets.UTF_8
            )
            LocalAdbManager.runShell(context, "sh '${copyScript.absolutePath}'")
            val stageOut = if (copyLog.exists()) copyLog.readText(StandardCharsets.UTF_8).trim() else ""
            val mtzToApply = if (stageOut.contains("STAGE_OK")) {
                TM_MTZ_DEST
            } else {
                "/storage/emulated/0/Download/HyperOS4-VietHoa/HyperOS4-VietHoa-DNT.mtz"
            }

            // 3. Launch ApplyThemeForScreenshot DIRECTLY from our foreground Activity (bypasses ADB error code -50!)
            var launchedForeground = false
            var fgError = ""
            withContext(Dispatchers.Main) {
                try {
                    val intent = Intent().apply {
                        component = ComponentName(TM_PKG, TM_APPLY_ACT)
                        putExtra("api_called_from", "Themes")
                        putExtra("theme_file_path", mtzToApply)
                        if (context !is Activity) {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    context.startActivity(intent)
                    launchedForeground = true
                } catch (e: Throwable) {
                    fgError = "${e.javaClass.simpleName}: ${e.message}"
                }
            }

            if (launchedForeground) {
                // Wait for Theme Manager to finish applying, then lock anti-reset via ADB
                delay(3000L)
                val antiResetScript = File(stageDir, "anti_reset.sh")
                antiResetScript.writeText(
                    "#!/system/bin/sh\n" +
                        "cmd jobscheduler cancel $TM_PKG 2>/dev/null || true\n" +
                        "cmd appops set $TM_PKG RUN_IN_BACKGROUND ignore 2>/dev/null || true\n" +
                        "cmd appops set $TM_PKG RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true\n",
                    StandardCharsets.UTF_8
                )
                LocalAdbManager.runShell(context, "sh '${antiResetScript.absolutePath}'")

                return@withContext Result.success(
                    ThemeInjectResult(
                        injectedToThemeManager = true,
                        needsFreeThemeDownload = false,
                        targetThemeTitle = "HyperOS 4 Việt Hoá (ApplyThemeForScreenshot)",
                        totalStrings = built.totalStringsMatched,
                        mtzPath = built.publicDisplayPath,
                        diagnosticLog = "Foreground startActivity OK -> $mtzToApply"
                    )
                )
            }

            // 4. Fallback diagnostics if startActivity threw SecurityException or ActivityNotFoundException
            val diagLog = File(stageDir, "diag_act.txt")
            val diagScript = File(stageDir, "diag_act.sh")
            diagScript.writeText(
                "#!/system/bin/sh\n" +
                    "exec > '${diagLog.absolutePath}' 2>&1\n" +
                    "dumpsys package $TM_PKG | grep -A 6 'ApplyThemeForScreenshot' | head -n 12\n",
                StandardCharsets.UTF_8
            )
            LocalAdbManager.runShell(context, "sh '${diagScript.absolutePath}'")
            val diagOut = if (diagLog.exists()) diagLog.readText(StandardCharsets.UTF_8).trim() else ""

            Result.success(
                ThemeInjectResult(
                    injectedToThemeManager = false,
                    needsFreeThemeDownload = false,
                    targetThemeTitle = "",
                    totalStrings = built.totalStringsMatched,
                    mtzPath = built.publicDisplayPath,
                    diagnosticLog = "FG_ERR=$fgError | $diagOut".take(650)
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
