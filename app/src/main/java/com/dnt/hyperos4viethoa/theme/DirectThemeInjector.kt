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
 * Applies our freshly generated HyperOS 4 Vietnamese .mtz DIRECTLY via Xiaomi Theme Manager's
 * internal ApplyThemeForScreenshot API over built-in Wireless ADB (UID 2000).
 *
 * Why this replaces .data/.mrm patching:
 * - Modifying .mrm/.mrc files inside .data/ breaks Xiaomi's .mra cryptographic hash check,
 *   causing Theme Manager to reject Apply with "error: downloadRight|413".
 * - ApplyThemeForScreenshot is Xiaomi's native local MTZ apply route (used by MTZ Tester /
 *   HyperOS MTZ Studio) that applies a local .mtz directly without server license validation,
 *   requiring ZERO manual free-theme downloads and ZERO manual taps in Themes.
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

            // 2. Copy .mtz directly into com.android.thememanager's own files/MIUI/theme/ directory
            //    (100% readable by Theme Manager on Android 17) & launch ApplyThemeForScreenshot
            val applyScript = File(stageDir, "apply_mtz_direct.sh")
            applyScript.writeText(
                "#!/system/bin/sh\n" +
                    "rm -f '$TM_DATA/meta/theme/$OLD_CUSTOM_ID.mrm' '$TM_DATA/content/theme/$OLD_CUSTOM_ID.mrc' '$TM_DATA/rights/theme/$OLD_CUSTOM_ID.mra' 2>/dev/null || true\n" +
                    "mkdir -p '$TM_THEME_DIR'\n" +
                    "cp -f '${stagedMtz.absolutePath}' '$TM_MTZ_DEST'\n" +
                    "chmod 644 '$TM_MTZ_DEST' 2>/dev/null || true\n" +
                    "ACT=\$(dumpsys package com.android.thememanager 2>/dev/null | grep -oE 'com\\.android\\.thememanager/[^ ]*ApplyTheme[^ ]*' | head -n 1)\n" +
                    "if [ -z \"\$ACT\" ]; then\n" +
                    "  ACT='com.android.thememanager/com.android.thememanager.ApplyThemeForScreenshot'\n" +
                    "fi\n" +
                    "echo \"RESOLVED_ACT=\$ACT\"\n" +
                    "OUT=\$(am start -f 268435456 -n \"\$ACT\" --es api_called_from Themes --es theme_file_path '$TM_MTZ_DEST' 2>&1)\n" +
                    "RC=\$?\n" +
                    "echo \"AM_RC=\$RC\"\n" +
                    "echo \"AM_OUT=\$OUT\"\n" +
                    "if [ \"\$RC\" -eq 0 ] && ! echo \"\$OUT\" | grep -qiE 'Error type|Exception|does not exist|Permission Denial'; then\n" +
                    "  sleep 2\n" +
                    "  cmd jobscheduler cancel com.android.thememanager 2>/dev/null || true\n" +
                    "  cmd appops set com.android.thememanager RUN_IN_BACKGROUND ignore 2>/dev/null || true\n" +
                    "  cmd appops set com.android.thememanager RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true\n" +
                    "  echo DIRECT_APPLY_OK\n" +
                    "else\n" +
                    "  echo DIRECT_APPLY_FAIL\n" +
                    "fi\n",
                StandardCharsets.UTF_8
            )

            val shellRes = LocalAdbManager.runShell(context, "sh '${applyScript.absolutePath}' 2>&1")
            val out = shellRes.getOrNull() ?: shellRes.exceptionOrNull()?.message ?: "NO_OUTPUT"
            val ok = out.contains("DIRECT_APPLY_OK")

            Result.success(
                ThemeInjectResult(
                    injectedToThemeManager = ok,
                    needsFreeThemeDownload = false,
                    targetThemeTitle = "HyperOS 4 Việt Hoá (Áp dụng trực tiếp)",
                    totalStrings = built.totalStringsMatched,
                    mtzPath = built.publicDisplayPath,
                    diagnosticLog = out.replace('\n', ' ').take(360)
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
