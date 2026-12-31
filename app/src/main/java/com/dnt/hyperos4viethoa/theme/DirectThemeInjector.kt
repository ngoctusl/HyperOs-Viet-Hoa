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
    val needsFreeThemeDownload: Boolean,
    val targetThemeTitle: String,
    val totalStrings: Int,
    val mtzPath: String,
    val diagnosticLog: String
)

/**
 * Hijacks/patches a real registered free theme in
 * /storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme/.data/
 * (preserving its exact localId, productId, onlineId, SQLite DB registration & .mra license)
 * and injects our live-extracted HyperOS 4 Vietnamese theme_values.xml modules into it.
 */
object DirectThemeInjector {

    private const val OLD_CUSTOM_ID = "dnt_viethoa_hyperos4"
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

            // 2. Discover any real downloaded theme .mrm in .data/meta/theme/ (excluding our old unregistered id)
            val probeScript = File(stageDir, "probe_theme.sh")
            val foundMrmCopy = File(stageDir, "target_orig.mrm")
            probeScript.writeText(
                "#!/system/bin/sh\n" +
                    "rm -f '$TM_DATA/meta/theme/$OLD_CUSTOM_ID.mrm' '$TM_DATA/content/theme/$OLD_CUSTOM_ID.mrc' '$TM_DATA/rights/theme/$OLD_CUSTOM_ID.mra' 2>/dev/null || true\n" +
                    "TARGET=\$(ls -t '$TM_DATA/meta/theme/'*.mrm 2>/dev/null | grep -v '$OLD_CUSTOM_ID' | head -n 1)\n" +
                    "if [ -z \"\$TARGET\" ]; then\n" +
                    "  echo NO_DOWNLOADED_THEME\n" +
                    "else\n" +
                    "  cp -f \"\$TARGET\" '${foundMrmCopy.absolutePath}'\n" +
                    "  echo \"FOUND_MRM=\$TARGET\"\n" +
                    "fi\n",
                StandardCharsets.UTF_8
            )
            val probeRes = LocalAdbManager.runShell(context, "sh '${probeScript.absolutePath}' 2>&1")
            val probeOut = probeRes.getOrNull() ?: probeRes.exceptionOrNull()?.message ?: ""

            if (probeOut.contains("NO_DOWNLOADED_THEME") || !foundMrmCopy.exists() || foundMrmCopy.length() < 10) {
                return@withContext Result.success(
                    ThemeInjectResult(
                        injectedToThemeManager = false,
                        needsFreeThemeDownload = true,
                        targetThemeTitle = "",
                        totalStrings = built.totalStringsMatched,
                        mtzPath = built.publicDisplayPath,
                        diagnosticLog = "Chưa có theme miễn phí nào được tải trong Chủ đề ($probeOut)"
                    )
                )
            }

            val targetMrmPath = probeOut.lines()
                .firstOrNull { it.contains("FOUND_MRM=") }
                ?.substringAfter("FOUND_MRM=")
                ?.trim()
                ?: return@withContext Result.failure(IllegalStateException("Không đọc được đường dẫn .mrm"))

            // 3. Parse real HyperOS 4 .mrm JSON & extract our localized module .mrc files
            val origJsonStr = foundMrmCopy.readText(StandardCharsets.UTF_8)
            val rootObj = JSONObject(origJsonStr)
            val localId = rootObj.optString("localId", File(targetMrmPath).nameWithoutExtension)
            val origTitle = rootObj.optJSONObject("titles")?.let { t ->
                t.optString("en_US").ifEmpty { t.optString("default").ifEmpty { t.optString("zh_CN") } }
            }.orEmpty().ifEmpty { localId }

            // Extract our localized module ZIPs from built.cacheFile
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

            // Patch subResources inside the real .mrm JSON while keeping all Xiaomi IDs & rights intact!
            val subArr = rootObj.optJSONArray("subResources") ?: JSONArray()
            val existingModPaths = LinkedHashMap<String, String>() // moduleCode -> existing contentPath
            for (i in 0 until subArr.length()) {
                val item = subArr.optJSONObject(i) ?: continue
                val code = item.optString("resourceCode").ifEmpty { item.optString("moduleCode") }
                val cPath = item.optString("contentPath")
                if (code.isNotEmpty() && cPath.isNotEmpty()) {
                    existingModPaths[code] = cPath
                }
            }

            val cmds = ArrayList<String>()
            val nowMs = System.currentTimeMillis()
            val sPath = stageDir.absolutePath

            for (mod in presentModules) {
                val existingContent = existingModPaths[mod]
                if (existingContent != null) {
                    // Overwrite the exact .mrc file already referenced by this registered theme!
                    cmds.add("mkdir -p \"\$(dirname '$existingContent')\"")
                    cmds.add("cp -f '$sPath/$mod.mrc' '$existingContent'")
                } else {
                    // Add a new subResource linked to this registered theme
                    val modLocalId = "${localId}_vi_${mod.replace('.', '_')}"
                    val modContentPath = "$TM_DATA/content/$mod/$modLocalId.mrc"
                    val modMetaPath = "$TM_DATA/meta/$mod/$modLocalId.mrm"
                    val modFile = File(stageDir, "$mod.mrc")

                    val modMeta = JSONObject().apply {
                        put("localId", modLocalId)
                        put("onlineId", rootObj.optString("onlineId", ""))
                        put("productId", rootObj.optString("productId", ""))
                        put("assemblyId", "")
                        put("moduleCode", mod)
                        put("platform", rootObj.optInt("platform", 15))
                        put("version", 1)
                        put("uiVersion", rootObj.optInt("uiVersion", 15))
                        put("size", modFile.length())
                        put("downloadTime", nowMs)
                        put("modifyTime", nowMs)
                        put("contentPath", modContentPath)
                        put("metaPath", modMetaPath)
                        put("titles", JSONObject().put("default", "$origTitle (Việt Hoá)"))
                    }
                    File(stageDir, "$mod.mrm").writeText(modMeta.toString(2), StandardCharsets.UTF_8)

                    cmds.add("mkdir -p '$TM_DATA/content/$mod' '$TM_DATA/meta/$mod'")
                    cmds.add("cp -f '$sPath/$mod.mrc' '$modContentPath'")
                    cmds.add("cp -f '$sPath/$mod.mrm' '$modMetaPath'")

                    subArr.put(
                        JSONObject().apply {
                            put("localId", modLocalId)
                            put("metaPath", modMetaPath)
                            put("contentPath", modContentPath)
                            put("resourceCode", mod)
                        }
                    )
                }
            }
            rootObj.put("subResources", subArr)

            // Also update the main theme .mrc if contentPath is present
            val mainContentPath = rootObj.optString("contentPath")
            val patchedMrmFile = File(stageDir, "patched.mrm")
            patchedMrmFile.writeText(rootObj.toString(2), StandardCharsets.UTF_8)

            cmds.add("cp -f '${patchedMrmFile.absolutePath}' '$targetMrmPath'")
            if (mainContentPath.isNotEmpty()) {
                val fullMrcCopy = File(stageDir, "main_vi.mrc")
                built.cacheFile.copyTo(fullMrcCopy, overwrite = true)
                cmds.add("cp -f '${fullMrcCopy.absolutePath}' '$mainContentPath'")
            }

            cmds.add("cmd jobscheduler cancel com.android.thememanager 2>/dev/null || true")
            cmds.add("cmd appops set com.android.thememanager RUN_IN_BACKGROUND ignore 2>/dev/null || true")
            cmds.add("cmd appops set com.android.thememanager RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true")
            cmds.add("am force-stop com.android.thememanager 2>/dev/null || true")
            cmds.add("echo PATCH_THEME_OK")

            val injectScript = File(stageDir, "inject_theme.sh")
            injectScript.writeText("#!/system/bin/sh\n" + cmds.joinToString("\n") + "\n", StandardCharsets.UTF_8)
            val shellRes = LocalAdbManager.runShell(context, "sh '${injectScript.absolutePath}' 2>&1")
            val out = shellRes.getOrNull() ?: shellRes.exceptionOrNull()?.message ?: "NO_OUTPUT"
            val ok = out.contains("PATCH_THEME_OK")

            Result.success(
                ThemeInjectResult(
                    injectedToThemeManager = ok,
                    needsFreeThemeDownload = false,
                    targetThemeTitle = origTitle,
                    totalStrings = built.totalStringsMatched,
                    mtzPath = built.publicDisplayPath,
                    diagnosticLog = "Target=$origTitle ($localId) | ${out.take(300)}"
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
