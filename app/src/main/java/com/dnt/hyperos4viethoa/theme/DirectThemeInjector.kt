package com.dnt.hyperos4viethoa.theme

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class ThemeInjectResult(
    val injectedToThemeManager: Boolean,
    val needsFreeThemeDownload: Boolean,
    val targetThemeTitle: String,
    val totalStrings: Int,
    val mtzPath: String,
    val diagnosticLog: String
)

/**
 * Stock HyperOS 4 China Themes removes both the Import (.mtz) button and ApplyThemeForScreenshot,
 * and rejects raw .data/ edits with error: downloadRight|413.
 *
 * Therefore v2.1.3 uses Xiaomi's official Local Backup & Restore (.bak) pipeline:
 * 1. Builds a fresh < 1 MB native HyperOS 4 Vietnamese .mtz from the device's own resources.arsc.
 * 2. Patches the user's latest MIUI/backup/AllBackup/.../Themes(com.android.thememanager).bak
 *    with our 2,613-string Vietnamese theme modules.
 * 3. Prompts Backup & Restore so HyperOS (UID 1000) restores our Vietnamese theme natively!
 */
object DirectThemeInjector {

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

            val bakRes = MiuiBackupPatcher.patchLatestThemeBackup(context, built, stageDir)
            if (bakRes.needsInitialBackup) {
                return@withContext Result.success(
                    ThemeInjectResult(
                        injectedToThemeManager = false,
                        needsFreeThemeDownload = true,
                        targetThemeTitle = "",
                        totalStrings = built.totalStringsMatched,
                        mtzPath = built.publicDisplayPath,
                        diagnosticLog = bakRes.diagnosticLog
                    )
                )
            }

            Result.success(
                ThemeInjectResult(
                    injectedToThemeManager = bakRes.ok,
                    needsFreeThemeDownload = false,
                    targetThemeTitle = "Backup ${bakRes.backupFolderName}",
                    totalStrings = built.totalStringsMatched,
                    mtzPath = built.publicDisplayPath,
                    diagnosticLog = bakRes.diagnosticLog
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
