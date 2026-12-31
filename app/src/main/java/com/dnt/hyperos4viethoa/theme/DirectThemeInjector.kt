package com.dnt.hyperos4viethoa.theme

import android.content.Context
import com.dnt.hyperos4viethoa.adb.LocalAdbManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

data class ThemeInjectResult(
    val injectedToThemeManager: Boolean,
    val totalStrings: Int,
    val mtzPath: String,
    val diagnosticLog: String
)

/**
 * Injects the locally-built HyperOS 4 Vietnamese theme modules directly into
 * /storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme/.data/
 * via built-in Wireless ADB (UID 2000) — identical to ThemeKit / HyperTheme / Theme_VH,
 * requiring ZERO root, ZERO Shizuku, and ZERO third-party MTZ editor apps.
 */
object DirectThemeInjector {

    private const val THEME_ID = "dnt_viethoa_hyperos4"
    private const val TM_DATA = "/storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme/.data"

    private val MODULE_NAMES = listOf(
        "com.android.settings",
        "com.android.systemui",
        "com.miui.home",
        "com.miui.securitycenter",
        "framework-res",
        "framework-miui-res"
    )

    suspend fun buildAndInjectOneTap(
        context: Context,
        mode: ThemeModeOption = ThemeModeOption.BOTH
    ): Result<ThemeInjectResult> = withContext(Dispatchers.IO) {
        try {
            // 1. Build fresh native .mtz tailored from this exact device's resources.arsc
            val buildRes = HyperOsThemeBuilder.buildNativeMtz(context, mode)
            if (buildRes.isFailure) {
                return@withContext Result.failure(buildRes.exceptionOrNull() ?: IllegalStateException("Lỗi tạo gói Theme"))
            }
            val built = buildRes.getOrThrow()

            // 2. Stage extracted module .mrc files + .mrm JSON metadata in a world-readable /data/local/tmp staging dir via ADB
            // First write staging files into app's externalCacheDir (readable by UID 2000 shell!)
            val stageDir = File(context.externalCacheDir ?: context.cacheDir, "dnt_theme_stage").apply {
                deleteRecursively()
                mkdirs()
            }

            // Copy full .mtz as theme.mrc
            val fullMrc = File(stageDir, "$THEME_ID.mrc")
            built.cacheFile.copyTo(fullMrc, overwrite = true)

            // Extract each inner module ZIP from the .mtz into stageDir/<module>.mrc
            val presentModules = ArrayList<String>()
            ZipFile(built.cacheFile).use { zf ->
                for (mod in MODULE_NAMES) {
                    val entry = zf.getEntry(mod) ?: continue
                    val outMod = File(stageDir, "$mod.mrc")
                    zf.getInputStream(entry).use { inp ->
                        FileOutputStream(outMod).use { out -> inp.copyTo(out) }
                    }
                    presentModules.add(mod)
                }
            }

            // Build per-module .mrm JSON and master theme .mrm JSON
            val subResources = JSONArray()
            val nowMs = System.currentTimeMillis()
            for (mod in presentModules) {
                val modLocalId = "${THEME_ID}_${mod.replace('.', '_')}"
                val modContentPath = "$TM_DATA/content/$mod/$modLocalId.mrc"
                val modMetaPath = "$TM_DATA/meta/$mod/$modLocalId.mrm"
                val modFile = File(stageDir, "$mod.mrc")

                val modMeta = JSONObject().apply {
                    put("localId", modLocalId)
                    put("onlineId", "")
                    put("productId", "")
                    put("assemblyId", "")
                    put("moduleCode", mod)
                    put("platform", 15)
                    put("version", 1)
                    put("uiVersion", 15)
                    put("size", modFile.length())
                    put("downloadTime", nowMs)
                    put("modifyTime", nowMs)
                    put("contentPath", modContentPath)
                    put("metaPath", modMetaPath)
                    put("isThirdParties", false)
                    put("titles", JSONObject().put("default", "HyperOS 4 Việt Hoá - DNT").put("en_US", "HyperOS 4 Việt Hoá - DNT"))
                    put("authors", JSONObject().put("default", "DNT"))
                    put("designers", JSONObject().put("default", "DNT"))
                }
                File(stageDir, "$mod.mrm").writeText(modMeta.toString(2), StandardCharsets.UTF_8)

                subResources.put(
                    JSONObject().apply {
                        put("localId", modLocalId)
                        put("metaPath", modMetaPath)
                        put("contentPath", modContentPath)
                        put("resourceCode", mod)
                    }
                )
            }

            val masterMeta = JSONObject().apply {
                put("localId", THEME_ID)
                put("onlineId", "")
                put("productId", "")
                put("assemblyId", "")
                put("platform", 15)
                put("version", 1)
                put("uiVersion", 15)
                put("size", fullMrc.length())
                put("downloadTime", nowMs)
                put("modifyTime", nowMs)
                put("contentPath", "$TM_DATA/content/theme/$THEME_ID.mrc")
                put("metaPath", "$TM_DATA/meta/theme/$THEME_ID.mrm")
                put("rightsPath", "$TM_DATA/rights/theme/$THEME_ID.mra")
                put("isThirdParties", false)
                put("titles", JSONObject().put("default", "HyperOS 4 Việt Hoá - DNT").put("en_US", "HyperOS 4 Việt Hoá - DNT").put("vi_VN", "HyperOS 4 Việt Hoá - DNT"))
                put("descriptions", JSONObject().put("default", "Việt hoá gốc HyperOS 4 (siêu nhẹ, giữ nguyên kính mờ)"))
                put("authors", JSONObject().put("default", "DNT"))
                put("designers", JSONObject().put("default", "DNT"))
                put("subResources", subResources)
            }
            File(stageDir, "$THEME_ID.mrm").writeText(masterMeta.toString(2), StandardCharsets.UTF_8)

            // 3. Inject into com.android.thememanager/.data/ via ADB shell (UID 2000)
            val sPath = stageDir.absolutePath
            val cmds = ArrayList<String>()
            cmds.add("mkdir -p '$TM_DATA/content/theme' '$TM_DATA/meta/theme' '$TM_DATA/rights/theme'")
            cmds.add("cp -f '$sPath/$THEME_ID.mrc' '$TM_DATA/content/theme/$THEME_ID.mrc'")
            cmds.add("cp -f '$sPath/$THEME_ID.mrm' '$TM_DATA/meta/theme/$THEME_ID.mrm'")
            // Copy an existing .mra rights file if present, else touch an empty rights marker
            cmds.add("FIRST_MRA=\$(ls '$TM_DATA/rights/theme/'*.mra 2>/dev/null | head -n 1); if [ -n \"\$FIRST_MRA\" ]; then cp -f \"\$FIRST_MRA\" '$TM_DATA/rights/theme/$THEME_ID.mra'; else touch '$TM_DATA/rights/theme/$THEME_ID.mra'; fi")

            for (mod in presentModules) {
                val modLocalId = "${THEME_ID}_${mod.replace('.', '_')}"
                cmds.add("mkdir -p '$TM_DATA/content/$mod' '$TM_DATA/meta/$mod'")
                cmds.add("cp -f '$sPath/$mod.mrc' '$TM_DATA/content/$mod/$modLocalId.mrc'")
                cmds.add("cp -f '$sPath/$mod.mrm' '$TM_DATA/meta/$mod/$modLocalId.mrm'")
            }

            // Verify written file + apply anti-reset + force-stop Theme Manager to reload index
            cmds.add("cmd jobscheduler cancel com.android.thememanager 2>/dev/null || true")
            cmds.add("cmd appops set com.android.thememanager RUN_IN_BACKGROUND ignore 2>/dev/null || true")
            cmds.add("cmd appops set com.android.thememanager RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true")
            cmds.add("am force-stop com.android.thememanager 2>/dev/null || true")
            cmds.add("if [ -f '$TM_DATA/meta/theme/$THEME_ID.mrm' ]; then echo INJECT_OK; else echo INJECT_DENIED; fi")

            val scriptFile = File(stageDir, "inject_theme.sh")
            scriptFile.writeText("#!/system/bin/sh\n" + cmds.joinToString("\n") + "\n", StandardCharsets.UTF_8)
            val shellRes = LocalAdbManager.runShell(context, "sh '${scriptFile.absolutePath}' 2>&1")
            val out = shellRes.getOrNull() ?: shellRes.exceptionOrNull()?.message ?: "NO_OUTPUT"
            val ok = out.contains("INJECT_OK")

            Result.success(
                ThemeInjectResult(
                    injectedToThemeManager = ok,
                    totalStrings = built.totalStringsMatched,
                    mtzPath = built.publicDisplayPath,
                    diagnosticLog = out.take(400)
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
