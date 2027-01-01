package com.dnt.hyperos4viethoa.theme

import android.content.Context
import com.dnt.hyperos4viethoa.adb.LocalAdbManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class BakPatchResult(
    val ok: Boolean,
    val needsInitialBackup: Boolean,
    val backupFolderName: String,
    val bakFileName: String,
    val diagnosticLog: String
)

/**
 * Patches Xiaomi Local Backup's Themes(com.android.thememanager).bak inside
 * /storage/emulated/0/MIUI/backup/AllBackup/<timestamp>/.
 *
 * Supports BOTH:
 * 1. HyperOS 4 ZIP-based .bak (PK\x03\x04 — verified live on OS4.0.2.0.XNKCNXM: contains description.xml
 *    at root or .data/ entries): injects our 6 live-extracted Vietnamese module ZIPs cleanly while
 *    preserving all original metadata & entries!
 * 2. Legacy MIUI ANDROID BACKUP TAR/zlib .bak.
 */
object MiuiBackupPatcher {

    private const val ALL_BACKUP_DIR = "/storage/emulated/0/MIUI/backup/AllBackup"
    private const val CUSTOM_ID = "dnt_viethoa_hyperos4"
    private const val MAGIC = "ANDROID BACKUP\n"

    private val MODULE_NAMES = listOf(
        "com.android.settings",
        "com.android.systemui",
        "com.miui.home",
        "com.miui.securitycenter",
        "framework-res",
        "framework-miui-res"
    )

    private data class TarItem(
        val name: String,
        val header: ByteArray,
        val data: ByteArray
    )

    suspend fun patchLatestThemeBackup(
        context: Context,
        built: ThemeBuildResult,
        stageDir: File
    ): BakPatchResult {
        val probeLog = File(stageDir, "bak_probe.txt")
        val origBakCopy = File(stageDir, "orig_themes.bak")
        val probeScript = File(stageDir, "probe_bak.sh")

        probeScript.writeText(
            "#!/system/bin/sh\n" +
                "exec > '${probeLog.absolutePath}' 2>&1\n" +
                "FOUND=\$(find '$ALL_BACKUP_DIR' -maxdepth 2 -type f -path '*/20*/*(com.android.thememanager).bak' 2>/dev/null | grep -viE 'ChuThaiSonLa|Font' | sort -r | head -n 1)\n" +
                "if [ -z \"\$FOUND\" ]; then\n" +
                "  echo NO_THEME_BAK\n" +
                "  exit 0\n" +
                "fi\n" +
                "cp -f \"\$FOUND\" '${origBakCopy.absolutePath}'\n" +
                "echo \"FOUND_BAK=\$FOUND\"\n",
            StandardCharsets.UTF_8
        )
        LocalAdbManager.runShell(context, "sh '${probeScript.absolutePath}'")
        val probeOut = if (probeLog.exists()) probeLog.readText(StandardCharsets.UTF_8).trim() else ""

        if (probeOut.contains("NO_THEME_BAK") || !origBakCopy.exists() || origBakCopy.length() < 32) {
            return BakPatchResult(
                ok = false,
                needsInitialBackup = true,
                backupFolderName = "",
                bakFileName = "",
                diagnosticLog = "Chưa có bản sao lưu Chủ đề trong MIUI/backup/AllBackup ($probeOut)"
            )
        }

        val deviceBakPath = probeOut.lines()
            .firstOrNull { it.startsWith("FOUND_BAK=") }
            ?.substringAfter("FOUND_BAK=")
            ?.trim()
            ?: return BakPatchResult(false, true, "", "", "Không đọc được đường dẫn file .bak")

        val deviceBakFile = File(deviceBakPath)
        val folderName = deviceBakFile.parentFile?.name.orEmpty()
        val bakName = deviceBakFile.name

        // Extract our 6 localized module ZIPs from built.cacheFile
        val modBytesMap = LinkedHashMap<String, ByteArray>()
        ZipFile(built.cacheFile).use { zf ->
            for (mod in MODULE_NAMES) {
                val e = zf.getEntry(mod) ?: continue
                modBytesMap[mod] = zf.getInputStream(e).use { it.readBytes() }
            }
        }
        val fullMtzBytes = built.cacheFile.readBytes()
        val rawBytes = origBakCopy.readBytes()

        val patchedBakFile = File(stageDir, "patched_themes.bak")
        val formatSummary: String

        // FORMAT 1: HyperOS 4 ZIP-based .bak (starts with PK\x03\x04)
        if (rawBytes.size >= 4 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte() &&
            rawBytes[2] == 0x03.toByte() && rawBytes[3] == 0x04.toByte()
        ) {
            formatSummary = patchZipFormatBak(origBakCopy, patchedBakFile, modBytesMap, fullMtzBytes)
        } else {
            // FORMAT 2: Legacy ANDROID BACKUP TAR/zlib .bak
            val magicBytes = MAGIC.toByteArray(StandardCharsets.US_ASCII)
            val magicIdx = indexOfBytes(rawBytes, magicBytes)
            if (magicIdx < 0) {
                return BakPatchResult(
                    ok = false,
                    needsInitialBackup = false,
                    backupFolderName = folderName,
                    bakFileName = bakName,
                    diagnosticLog = "Định dạng .bak không hỗ trợ (size=${rawBytes.size}, head=${rawBytes.take(16).joinToString(",")})"
                )
            }
            val tarRes = patchAndroidBackupTarBak(rawBytes, magicIdx, patchedBakFile, modBytesMap, fullMtzBytes)
            if (tarRes.startsWith("ERR:")) {
                return BakPatchResult(false, false, folderName, bakName, tarRes.removePrefix("ERR:"))
            }
            formatSummary = tarRes
        }

        // Push patched .bak back over the exact original backup file & lock anti-reset
        val pushLog = File(stageDir, "bak_push.txt")
        val pushScript = File(stageDir, "push_bak.sh")
        val newSize = patchedBakFile.length()
        pushScript.writeText(
            "#!/system/bin/sh\n" +
                "exec > '${pushLog.absolutePath}' 2>&1\n" +
                "cp -f '${patchedBakFile.absolutePath}' '$deviceBakPath'\n" +
                "chmod 644 '$deviceBakPath' 2>/dev/null || true\n" +
                "cmd jobscheduler cancel com.android.thememanager >/dev/null 2>&1 || true\n" +
                "cmd appops set com.android.thememanager RUN_IN_BACKGROUND ignore >/dev/null 2>&1 || true\n" +
                "cmd appops set com.android.thememanager RUN_ANY_IN_BACKGROUND ignore >/dev/null 2>&1 || true\n" +
                "echo BAK_PATCH_OK_SIZE=$newSize\n",
            StandardCharsets.UTF_8
        )
        LocalAdbManager.runShell(context, "sh '${pushScript.absolutePath}'")
        val pushOut = if (pushLog.exists()) pushLog.readText(StandardCharsets.UTF_8).trim() else ""
        val ok = pushOut.contains("BAK_PATCH_OK_SIZE=")

        return BakPatchResult(
            ok = ok,
            needsInitialBackup = false,
            backupFolderName = folderName,
            bakFileName = bakName,
            diagnosticLog = "BAK=$folderName/$bakName | $formatSummary | $pushOut".take(650)
        )
    }

    private fun patchZipFormatBak(
        origBakZip: File,
        outBakZip: File,
        modBytesMap: Map<String, ByteArray>,
        fullMtzBytes: ByteArray
    ): String {
        val origNames = ArrayList<String>()
        ZipFile(origBakZip).use { zf ->
            val en = zf.entries()
            while (en.hasMoreElements()) {
                origNames.add(en.nextElement().name)
            }
        }

        val hasRootDesc = origNames.any { it.equals("description.xml", ignoreCase = true) }
        val dataPrefix = origNames.firstOrNull { it.contains(".data/") }
            ?.substringBefore(".data/")
            ?.let { "${it}.data" }

        val injected = LinkedHashMap<String, ByteArray>()
        val modeTag: String
        if (hasRootDesc || dataPrefix == null) {
            // Root-level HyperOS Theme Backup ZIP (contains description.xml + theme modules)
            modeTag = "ZIP_ROOT_MTZ"
            for ((mod, bytes) in modBytesMap) {
                injected[mod] = bytes
            }
        } else {
            // .data-structured Backup ZIP
            modeTag = "ZIP_DATA($dataPrefix)"
            val nowMs = System.currentTimeMillis()
            val devDataBase = "/storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme/.data"
            val subArr = JSONArray()
            for ((mod, mBytes) in modBytesMap) {
                val modId = "${CUSTOM_ID}_${mod.replace('.', '_')}"
                val modContentDev = "$devDataBase/content/$mod/$modId.mrc"
                val modMetaDev = "$devDataBase/meta/$mod/$modId.mrm"
                val modMeta = JSONObject().apply {
                    put("localId", modId)
                    put("onlineId", "")
                    put("productId", "")
                    put("moduleCode", mod)
                    put("platform", 15)
                    put("version", 1)
                    put("uiVersion", 15)
                    put("size", mBytes.size)
                    put("downloadTime", nowMs)
                    put("modifyTime", nowMs)
                    put("contentPath", modContentDev)
                    put("metaPath", modMetaDev)
                    put("titles", JSONObject().put("default", "HyperOS 4 Việt Hoá (DNT)"))
                }
                injected["$dataPrefix/content/$mod/$modId.mrc"] = mBytes
                injected["$dataPrefix/meta/$mod/$modId.mrm"] = modMeta.toString(2).toByteArray(StandardCharsets.UTF_8)
                subArr.put(
                    JSONObject().apply {
                        put("localId", modId)
                        put("metaPath", modMetaDev)
                        put("contentPath", modContentDev)
                        put("resourceCode", mod)
                    }
                )
            }
            val mainMrm = JSONObject().apply {
                put("localId", CUSTOM_ID)
                put("onlineId", "")
                put("productId", "")
                put("moduleCode", "theme")
                put("platform", 15)
                put("version", 1)
                put("uiVersion", 15)
                put("size", fullMtzBytes.size)
                put("downloadTime", nowMs)
                put("modifyTime", nowMs)
                put("contentPath", "$devDataBase/content/theme/$CUSTOM_ID.mrc")
                put("metaPath", "$devDataBase/meta/theme/$CUSTOM_ID.mrm")
                put("titles", JSONObject().put("default", "HyperOS 4 Việt Hoá (DNT)"))
                put("subResources", subArr)
            }
            injected["$dataPrefix/content/theme/$CUSTOM_ID.mrc"] = fullMtzBytes
            injected["$dataPrefix/meta/theme/$CUSTOM_ID.mrm"] = mainMrm.toString(2).toByteArray(StandardCharsets.UTF_8)
        }

        ZipOutputStream(FileOutputStream(outBakZip)).use { zos ->
            ZipFile(origBakZip).use { zf ->
                val en = zf.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    if (injected.containsKey(e.name)) continue
                    zos.putNextEntry(ZipEntry(e.name))
                    if (!e.isDirectory) {
                        zf.getInputStream(e).use { it.copyTo(zos) }
                    }
                    zos.closeEntry()
                }
            }
            for ((path, bytes) in injected) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(bytes)
                zos.closeEntry()
            }
        }

        val sample = origNames.take(10).joinToString(", ")
        return "$modeTag (orig=${origNames.size}, injected=${injected.size}, entries=[$sample])"
    }

    private fun patchAndroidBackupTarBak(
        rawBytes: ByteArray,
        magicIdx: Int,
        patchedBakFile: File,
        modBytesMap: Map<String, ByteArray>,
        fullMtzBytes: ByteArray
    ): String {
        val miuiPrefix = rawBytes.copyOfRange(0, magicIdx)
        var cursor = magicIdx
        val headerLines = ArrayList<String>(4)
        for (k in 0 until 4) {
            val nl = indexOfByte(rawBytes, '\n'.code.toByte(), cursor)
            if (nl < 0) return "ERR:Header ANDROID BACKUP thiếu dòng $k"
            headerLines.add(String(rawBytes, cursor, nl - cursor, StandardCharsets.US_ASCII).trim())
            cursor = nl + 1
        }
        val abHeaderBytes = rawBytes.copyOfRange(magicIdx, cursor)
        val compressed = headerLines.getOrNull(2) == "1"
        val encryption = headerLines.getOrNull(3).orEmpty()
        if (!encryption.equals("none", ignoreCase = true)) {
            return "ERR:Bản sao lưu đang bật mã hóa ($encryption). Hãy tắt mã hóa sao lưu."
        }

        val payloadBytes = rawBytes.copyOfRange(cursor, rawBytes.size)
        val tarIn: InputStream = if (compressed) {
            InflaterInputStream(ByteArrayInputStream(payloadBytes))
        } else {
            ByteArrayInputStream(payloadBytes)
        }
        val existingEntries = readTarEntries(tarIn)
        val efBase = "apps/com.android.thememanager/ef/MIUI/theme/.data"
        val devDataBase = "/storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme/.data"
        val nowMs = System.currentTimeMillis()
        val subArr = JSONArray()
        val injectedEntries = LinkedHashMap<String, ByteArray>()

        for ((mod, mBytes) in modBytesMap) {
            val modId = "${CUSTOM_ID}_${mod.replace('.', '_')}"
            val modContentDev = "$devDataBase/content/$mod/$modId.mrc"
            val modMetaDev = "$devDataBase/meta/$mod/$modId.mrm"
            val modMeta = JSONObject().apply {
                put("localId", modId)
                put("moduleCode", mod)
                put("platform", 15)
                put("version", 1)
                put("uiVersion", 15)
                put("size", mBytes.size)
                put("downloadTime", nowMs)
                put("modifyTime", nowMs)
                put("contentPath", modContentDev)
                put("metaPath", modMetaDev)
                put("titles", JSONObject().put("default", "HyperOS 4 Việt Hoá (DNT)"))
            }
            injectedEntries["$efBase/content/$mod/$modId.mrc"] = mBytes
            injectedEntries["$efBase/meta/$mod/$modId.mrm"] = modMeta.toString(2).toByteArray(StandardCharsets.UTF_8)
            subArr.put(
                JSONObject().apply {
                    put("localId", modId)
                    put("metaPath", modMetaDev)
                    put("contentPath", modContentDev)
                    put("resourceCode", mod)
                }
            )
        }

        val mainMrm = JSONObject().apply {
            put("localId", CUSTOM_ID)
            put("moduleCode", "theme")
            put("platform", 15)
            put("version", 1)
            put("uiVersion", 15)
            put("size", fullMtzBytes.size)
            put("downloadTime", nowMs)
            put("modifyTime", nowMs)
            put("contentPath", "$devDataBase/content/theme/$CUSTOM_ID.mrc")
            put("metaPath", "$devDataBase/meta/theme/$CUSTOM_ID.mrm")
            put("titles", JSONObject().put("default", "HyperOS 4 Việt Hoá (DNT)"))
            put("subResources", subArr)
        }
        injectedEntries["$efBase/content/theme/$CUSTOM_ID.mrc"] = fullMtzBytes
        injectedEntries["$efBase/meta/theme/$CUSTOM_ID.mrm"] = mainMrm.toString(2).toByteArray(StandardCharsets.UTF_8)

        FileOutputStream(patchedBakFile).use { fos ->
            fos.write(miuiPrefix)
            fos.write(abHeaderBytes)
            val tarOut: OutputStream = if (compressed) DeflaterOutputStream(fos) else fos
            for (item in existingEntries) {
                if (injectedEntries.containsKey(item.name)) continue
                writeRawTarItem(tarOut, item)
            }
            for ((path, data) in injectedEntries) {
                writeNewTarFile(tarOut, path, data, nowMs / 1000L)
            }
            tarOut.write(ByteArray(1024))
            if (tarOut is DeflaterOutputStream) tarOut.finish()
            tarOut.flush()
        }
        return "TAR_AB (entries=${existingEntries.size}+${injectedEntries.size}, cmp=$compressed)"
    }

    private fun readTarEntries(input: InputStream): List<TarItem> {
        val items = ArrayList<TarItem>()
        val hdr = ByteArray(512)
        while (true) {
            if (!readFully(input, hdr)) break
            if (hdr.all { it == 0.toByte() }) break
            val name = parseTarName(hdr)
            val size = parseOctal(hdr, 124, 12)
            val data = if (size > 0) {
                val buf = ByteArray(size.toInt())
                readFully(input, buf)
                val pad = ((512L - (size % 512L)) % 512L).toInt()
                if (pad > 0) readFully(input, ByteArray(pad))
                buf
            } else ByteArray(0)
            items.add(TarItem(name, hdr.copyOf(), data))
        }
        return items
    }

    private fun writeRawTarItem(out: OutputStream, item: TarItem) {
        out.write(item.header)
        if (item.data.isNotEmpty()) {
            out.write(item.data)
            val pad = (512 - (item.data.size % 512)) % 512
            if (pad > 0) out.write(ByteArray(pad))
        }
    }

    private fun writeNewTarFile(out: OutputStream, fullPath: String, data: ByteArray, mtimeSec: Long) {
        val hdr = ByteArray(512)
        val pathBytes = fullPath.toByteArray(StandardCharsets.UTF_8)
        if (pathBytes.size <= 100) {
            System.arraycopy(pathBytes, 0, hdr, 0, pathBytes.size)
        } else {
            val slash = fullPath.lastIndexOf('/', 154)
            if (slash > 0 && (fullPath.length - slash - 1) <= 100) {
                val prefix = fullPath.substring(0, slash).toByteArray(StandardCharsets.UTF_8)
                val name = fullPath.substring(slash + 1).toByteArray(StandardCharsets.UTF_8)
                System.arraycopy(name, 0, hdr, 0, name.size)
                System.arraycopy(prefix, 0, hdr, 345, prefix.size)
            } else {
                System.arraycopy(pathBytes, 0, hdr, 0, minOf(100, pathBytes.size))
            }
        }
        writeAscii(hdr, 100, "0000644\u0000")
        writeAscii(hdr, 108, "0000000\u0000")
        writeAscii(hdr, 116, "0000000\u0000")
        writeAscii(hdr, 124, String.format("%011o\u0000", data.size))
        writeAscii(hdr, 136, String.format("%011o\u0000", mtimeSec))
        for (i in 148 until 156) hdr[i] = ' '.code.toByte()
        hdr[156] = '0'.code.toByte()
        writeAscii(hdr, 257, "ustar\u0000")
        writeAscii(hdr, 263, "00")

        var sum = 0
        for (b in hdr) sum += (b.toInt() and 0xFF)
        writeAscii(hdr, 148, String.format("%06o\u0000 ", sum))

        out.write(hdr)
        if (data.isNotEmpty()) {
            out.write(data)
            val pad = (512 - (data.size % 512)) % 512
            if (pad > 0) out.write(ByteArray(pad))
        }
    }

    private fun writeAscii(buf: ByteArray, offset: Int, str: String) {
        val b = str.toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(b, 0, buf, offset, b.size)
    }

    private fun parseTarName(hdr: ByteArray): String {
        val nameEnd = (0 until 100).firstOrNull { hdr[it] == 0.toByte() } ?: 100
        val name = String(hdr, 0, nameEnd, StandardCharsets.UTF_8)
        val prefEnd = (345 until 500).firstOrNull { hdr[it] == 0.toByte() } ?: 500
        val prefix = if (prefEnd > 345) String(hdr, 345, prefEnd - 345, StandardCharsets.UTF_8) else ""
        return if (prefix.isNotEmpty()) "$prefix/$name" else name
    }

    private fun parseOctal(hdr: ByteArray, offset: Int, length: Int): Long {
        val s = String(hdr, offset, length, StandardCharsets.US_ASCII).trim('\u0000', ' ')
        return if (s.isEmpty()) 0L else s.toLongOrNull(8) ?: 0L
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val r = input.read(buf, off, buf.size - off)
            if (r < 0) return false
            off += r
        }
        return true
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun indexOfByte(arr: ByteArray, target: Byte, start: Int): Int {
        for (i in start until arr.size) {
            if (arr[i] == target) return i
        }
        return -1
    }
}
