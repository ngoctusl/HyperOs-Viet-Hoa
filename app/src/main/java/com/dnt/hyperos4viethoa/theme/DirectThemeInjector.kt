package com.dnt.hyperos4viethoa.theme

import android.content.Context
import com.dnt.hyperos4viethoa.adb.LocalAdbManager
import kotlinx.coroutines.Dispatchers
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
 * Applies our freshly generated HyperOS 4 Vietnamese .mtz directly via Xiaomi Theme Manager
 * over built-in Wireless ADB (UID 2000), writing clean output to a log file (no PTY echo truncation).
 */
object DirectThemeInjector {

    private const val OLD_CUSTOM_ID = "dnt_viethoa_hyperos4"
    private const val TM_THEME_DIR = "/storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme"
    private const val TM_DATA = "$TM_THEME_DIR/.data"
    private const val TM_MTZ_DEST = "$TM_THEME_DIR/HyperOS4-VietHoa-DNT.mtz"

    suspend fun buildAndInjectOneTap(
        context: Context,
        mode: ThemeModeOption = ThemeModeOption.BOTH
    ): Result<ThemeInjectResult> = withContext(Dispatchers.IO) {
        try {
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
            val outLog = File(stageDir, "apply_out.txt")

            val applyScript = File(stageDir, "apply_mtz_direct.sh")
            applyScript.writeText(
                "#!/system/bin/sh\n" +
                    "exec > '${outLog.absolutePath}' 2>&1\n" +
                    "rm -f '$TM_DATA/meta/theme/$OLD_CUSTOM_ID.mrm' '$TM_DATA/content/theme/$OLD_CUSTOM_ID.mrc' '$TM_DATA/rights/theme/$OLD_CUSTOM_ID.mra' 2>/dev/null || true\n" +
                    "mkdir -p '$TM_THEME_DIR'\n" +
                    "cp -f '${stagedMtz.absolutePath}' '$TM_MTZ_DEST'\n" +
                    "chmod 644 '$TM_MTZ_DEST' 2>/dev/null || true\n" +
                    "TM_VER=\$(dumpsys package com.android.thememanager 2>/dev/null | grep -m1 'versionName=' | tr -d ' ')\n" +
                    "echo \"TM_VER=\$TM_VER\"\n" +
                    "ACT=\$(dumpsys package com.android.thememanager 2>/dev/null | grep -oE 'com\\.android\\.thememanager/[^ ]*ApplyTheme[^ ]*' | head -n 1)\n" +
                    "if [ -z \"\$ACT\" ]; then\n" +
                    "  ACT='com.android.thememanager/com.android.thememanager.ApplyThemeForScreenshot'\n" +
                    "fi\n" +
                    "echo \"TRY_A=\$ACT\"\n" +
                    "OUT=\$(am start -f 268435456 -n \"\$ACT\" --es api_called_from Themes --es theme_file_path '$TM_MTZ_DEST' 2>&1)\n" +
                    "RC=\$?\n" +
                    "echo \"A_RC=\$RC A_OUT=\$OUT\"\n" +
                    "if [ \"\$RC\" -eq 0 ] && ! echo \"\$OUT\" | grep -qiE 'Error type|Exception|does not exist|Permission Denial|Error:'; then\n" +
                    "  sleep 2\n" +
                    "  cmd jobscheduler cancel com.android.thememanager 2>/dev/null || true\n" +
                    "  cmd appops set com.android.thememanager RUN_IN_BACKGROUND ignore 2>/dev/null || true\n" +
                    "  cmd appops set com.android.thememanager RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true\n" +
                    "  echo DIRECT_APPLY_OK\n" +
                    "  exit 0\n" +
                    "fi\n" +
                    "echo '---MATCHING_ACTS---'\n" +
                    "dumpsys package com.android.thememanager 2>/dev/null | grep -oE 'com\\.android\\.thememanager/[^ ]+' | grep -iE 'apply|import|mtz|local|preview|detail' | sort -u | head -n 12\n" +
                    "echo DIRECT_APPLY_FAIL\n",
                StandardCharsets.UTF_8
            )

            val shellRes = LocalAdbManager.runShell(context, "sh '${applyScript.absolutePath}'")
            val cleanOut = if (outLog.exists() && outLog.length() > 0) {
                outLog.readText(StandardCharsets.UTF_8).trim()
            } else {
                (shellRes.getOrNull() ?: shellRes.exceptionOrNull()?.message ?: "NO_OUTPUT").takeLast(400)
            }
            val ok = cleanOut.contains("DIRECT_APPLY_OK")

            Result.success(
                ThemeInjectResult(
                    injectedToThemeManager = ok,
                    needsFreeThemeDownload = false,
                    targetThemeTitle = "HyperOS 4 Việt Hoá (Áp dụng trực tiếp)",
                    totalStrings = built.totalStringsMatched,
                    mtzPath = built.publicDisplayPath,
                    diagnosticLog = cleanOut.take(700)
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
