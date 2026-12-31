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
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class ThemeInjectResult(
    val injectedToThemeManager: Boolean,
    val needsFreeThemeDownload: Boolean,
    val targetThemeTitle: String,
    val totalStrings: Int,
    val mtzPath: String,
    val diagnosticLog: String
)

/**
 * Hijacks/patches a real official downloaded free theme in
 * /storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme/.data/
 * Strictly skips third-party / zFont 3 / unlicensed themes (which trigger error: downloadRight|413),
 * preserves the official theme's exact localId, productId, onlineId, .mra license & thumbnails,
 * and merges our live-extracted HyperOS 4 Vietnamese theme_values.xml modules into it.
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

    private data class CandidateMrm(
        val origDevicePath: String,
        val localCopy: File,
        val rootObj: JSONObject,
        val localId: String,
        val title: String,
        val hasRightsFile: Boolean,
        val hasOnlineId: Boolean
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
            val mrmsDir = File(stageDir, "mrms").apply { mkdirs() }

            // 2. Copy all .mrm files and list .mra license files so we strictly pick an official licensed theme
            val probeScript = File(stageDir, "probe_theme.sh")
            probeScript.writeText(
                "#!/system/bin/sh\n" +
                    "rm -f '$TM_DATA/meta/theme/$OLD_CUSTOM_ID.mrm' '$TM_DATA/content/theme/$OLD_CUSTOM_ID.mrc' '$TM_DATA/rights/theme/$OLD_CUSTOM_ID.mra' 2>/dev/null || true\n" +
                    "for f in '$TM_DATA/meta/theme/'*.mrm; do\n" +
                    "  [ -f \"\$f\" ] || continue\n" +
                    "  bn=\$(basename \"\$f\")\n" +
                    "  cp -f \"\$f\" '${mrmsDir.absolutePath}/'\"\$bn\" 2>/dev/null || true\n" +
                    "  echo \"MRM_FILE=\$f\"\n" +
                    "done\n" +
                    "for r in '$TM_DATA/rights/theme/'*.mra; do\n" +
                    "  [ -f \"\$r\" ] || continue\n" +
                    "  echo \"MRA_FILE=\$r\"\n" +
                    "done\n",
                StandardCharsets.UTF_8
            )
            val probeRes = LocalAdbManager.runShell(context, "sh '${probeScript.absolutePath}' 2>&1")
            val probeOut = probeRes.getOrNull() ?: probeRes.exceptionOrNull()?.message ?: ""

            val deviceMrmByName = LinkedHashMap<String, String>()
            val existingRightsNames = HashSet<String>()
            for (line in probeOut.lines()) {
                when {
                    line.contains("MRM_FILE=") -> {
                        val p = line.substringAfter("MRM_FILE=").trim()
                        if (p.isNotEmpty()) deviceMrmByName[File(p).name] = p
                    }
                    line.contains("MRA_FILE=") -> {
                        val p = line.substringAfter("MRA_FILE=").trim()
                        if (p.isNotEmpty()) existingRightsNames.add(File(p).nameWithoutExtension)
                    }
                }
            }

            // Filter out zFont / custom / unlicensed themes that trigger error: downloadRight|413
            val skippedReasons = ArrayList<String>()
            val candidates = ArrayList<CandidateMrm>()
            for (file in (mrmsDir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList())) {
                if (!file.name.endsWith(".mrm")) continue
                if (file.nameWithoutExtension == OLD_CUSTOM_ID) continue
                val origPath = deviceMrmByName[file.name] ?: "$TM_DATA/meta/theme/${file.name}"
                try {
                    val raw = file.readText(StandardCharsets.UTF_8)
                    val lower = raw.lowercase()
                    if (lower.contains("zfont") || lower.contains("this font was packed")) {
                        skippedReasons.add("Bỏ qua gói zFont: ${file.nameWithoutExtension}")
                        continue
                    }
                    val obj = JSONObject(raw)
                    val localId = obj.optString("localId", file.nameWithoutExtension)
                    val onlineId = obj.optString("onlineId", "").trim()
                    val productId = obj.optString("productId", "").trim()
                    val rightsPath = obj.optString("rightsPath", "").trim()
                    val title = obj.optJSONObject("titles")?.let { t ->
                        t.optString("en_US").ifEmpty { t.optString("default").ifEmpty { t.optString("zh_CN") } }
                    }.orEmpty().ifEmpty { localId }

                    val hasOnline = onlineId.isNotEmpty() || productId.isNotEmpty()
                    val hasMra = existingRightsNames.contains(localId) ||
                        existingRightsNames.contains(file.nameWithoutExtension) ||
                        (rightsPath.isNotEmpty() && existingRightsNames.contains(File(rightsPath).nameWithoutExtension))

                    if (!hasOnline && !hasMra) {
                        skippedReasons.add("Bỏ qua gói không bản quyền Xiaomi: $title")
                        continue
                    }

                    candidates.add(
                        CandidateMrm(
                            origDevicePath = origPath,
                            localCopy = file,
                            rootObj = obj,
                            localId = localId,
                            title = title,
                            hasRightsFile = hasMra,
                            hasOnlineId = hasOnline
                        )
                    )
                } catch (_: Throwable) {
                    skippedReasons.add("Lỗi đọc ${file.name}")
                }
            }

            // Strongly prefer a theme that ALREADY has a valid .mra rights file on disk
            val chosen = candidates.sortedWith(
                compareByDescending<CandidateMrm> { it.hasRightsFile }
                    .thenByDescending { it.hasOnlineId }
            ).firstOrNull()

            if (chosen == null) {
                val skipSummary = if (skippedReasons.isEmpty()) "Chưa có theme nào trong kho" else skippedReasons.joinToString("; ")
                return@withContext Result.success(
                    ThemeInjectResult(
                        injectedToThemeManager = false,
                        needsFreeThemeDownload = true,
                        targetThemeTitle = "",
                        totalStrings = built.totalStringsMatched,
                        mtzPath = built.publicDisplayPath,
                        diagnosticLog = "Cần tải 1 theme miễn phí chính chủ từ kho Xiaomi ($skipSummary)"
                    )
                )
            }

            val rootObj = chosen.rootObj
            val localId = chosen.localId
            val origTitle = chosen.title
            val targetMrmPath = chosen.origDevicePath

            // 3. Extract our localized module ZIPs from built.cacheFile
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

            // 4. Patch subResources inside the real .mrm JSON while keeping all Xiaomi IDs & .mra rights intact
            val subArr = rootObj.optJSONArray("subResources") ?: JSONArray()
            val existingModPaths = LinkedHashMap<String, String>()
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
                    cmds.add("mkdir -p \"\$(dirname '$existingContent')\"")
                    cmds.add("cp -f '$sPath/$mod.mrc' '$existingContent'")
                } else {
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

            // 5. Merge our localized modules into the original main .mrc archive (preserving official description.xml & previews)
            val mainContentPath = rootObj.optString("contentPath")
            val mergedMainMrc = File(stageDir, "main_merged.mrc")
            var mergedMainOk = false
            if (mainContentPath.isNotEmpty()) {
                val origMainCopy = File(stageDir, "orig_main.mrc")
                val fetchMainScript = File(stageDir, "fetch_main.sh")
                fetchMainScript.writeText(
                    "#!/system/bin/sh\ncp -f '$mainContentPath' '${origMainCopy.absolutePath}' 2>/dev/null || true\n",
                    StandardCharsets.UTF_8
                )
                LocalAdbManager.runShell(context, "sh '${fetchMainScript.absolutePath}' 2>&1")
                if (origMainCopy.exists() && origMainCopy.length() > 64) {
                    mergedMainOk = mergeModulesIntoMainMrc(origMainCopy, stageDir, presentModules, mergedMainMrc)
                }
            }

            val patchedMrmFile = File(stageDir, "patched.mrm")
            patchedMrmFile.writeText(rootObj.toString(2), StandardCharsets.UTF_8)

            cmds.add("cp -f '${patchedMrmFile.absolutePath}' '$targetMrmPath'")
            if (mainContentPath.isNotEmpty() && mergedMainOk && mergedMainMrc.exists()) {
                cmds.add("cp -f '${mergedMainMrc.absolutePath}' '$mainContentPath'")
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
                    diagnosticLog = "Target=$origTitle ($localId, mra=${chosen.hasRightsFile}, mergedMain=$mergedMainOk) | ${out.take(260)}"
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun mergeModulesIntoMainMrc(
        origMainMrc: File,
        stageDir: File,
        presentModules: List<String>,
        outFile: File
    ): Boolean {
        return try {
            val moduleSet = presentModules.toHashSet()
            ZipOutputStream(FileOutputStream(outFile)).use { zos ->
                ZipFile(origMainMrc).use { origZip ->
                    val entries = origZip.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (moduleSet.contains(e.name)) continue
                        zos.putNextEntry(ZipEntry(e.name))
                        if (!e.isDirectory) {
                            origZip.getInputStream(e).use { it.copyTo(zos) }
                        }
                        zos.closeEntry()
                    }
                }
                for (mod in presentModules) {
                    val modFile = File(stageDir, "$mod.mrc")
                    if (!modFile.exists()) continue
                    zos.putNextEntry(ZipEntry(mod))
                    modFile.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }
}
