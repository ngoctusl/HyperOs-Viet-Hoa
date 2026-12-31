package com.dnt.hyperos4viethoa.theme

import android.content.Context
import com.dnt.hyperos4viethoa.adb.LocalAdbManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import java.util.zip.ZipFile

data class BakPatchResult(
    val ok: Boolean,
    val needsInitialBackup: Boolean,
    val backupFolderName: String,
    val bakFileName: String,
    val diagnosticLog: String
)

/**
 * Patches Xiaomi Local Backup's Themes(com.android.thememanager).bak inside
 * /storage/emulated/0/MIUI/backup/AllBackup/<timestamp>/ so HyperOS 4's own
 * Backup & Restore (UID 1000) restores our 2,613-string Vietnamese theme natively
 * without requiring Root, Import button, or triggering error: downloadRight|413.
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
                "FOUND=\$(find '$ALL_BACKUP_DIR' -maxdepth 2 -type f -name '*(com.android.thememanager).bak' 2>/dev/null | sort -r | head -n 1)\n" +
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

        val rawBytes = origBakCopy.readBytes()
        val magicBytes = MAGIC.toByteArray(StandardCharsets.US_ASCII)
        val magicIdx = indexOfBytes(rawBytes, magicBytes)
        if (magicIdx < 0) {
            return BakPatchResult(
                ok = false,
                needsInitialBackup = false,
                backupFolderName = folderName,
                bakFileName = bakName,
                diagnosticLog = "File .bak không có header ANDROID BACKUP (size=${rawBytes.size}, head=${rawBytes.take(32).joinToString(",")})"
            )
        }

        val miuiPrefix = rawBytes.copyOfRange(0, magicIdx)
        // Parse 4-line ANDROID BACKUP header: magic, version, compressed (0/1), encryption (none/AES-256)
        var cursor = magicIdx
        val headerLines = ArrayList<String>(4)
        for (k in 0 until 4) {
            val nl = indexOfByte(rawBytes, '\n'.code.toByte(), cursor)
            if (nl < 0) {
                return BakPatchResult(false, false, folderName, bakName, "Header ANDROID BACKUP bị thiếu dòng $k")
            }
            headerLines.add(String(rawBytes, cursor, nl - cursor, StandardCharsets.US_ASCII).trim())
            cursor = nl + 1
        }
        val abHeaderBytes = rawBytes.copyOfRange(magicIdx, cursor)
        val compressed = headerLines.getOrNull(2) == "1"
        val encryption = headerLines.getOrNull(3).orEmpty()
        if (!encryption.equals("none", ignoreCase = true)) {
            return BakPatchResult(
                ok = false,
                needsInitialBackup = false,
                backupFolderName = folderName,
                bakFileName = bakName,
                diagnosticLog = "Bản sao lưu đang bật mã hóa ($encryption). Hãy tắt mã hóa sao lưu rồi sao lưu lại Chủ đề."
            )
        }

        // Read existing TAR entries from .bak
        val payloadBytes = rawBytes.copyOfRange(cursor, rawBytes.size)
        val tarIn: InputStream = if (compressed) {
            InflaterInputStream(ByteArrayInputStream(payloadBytes))
        } else {
            ByteArrayInputStream(payloadBytes)
        }
        val existingEntries = readTarEntries(tarIn)
        val entryNamesSample = existingEntries.take(8).joinToString(", ") { it.name }

        // Extract our 6 localized module ZIPs from built.cacheFile
        val modBytesMap = LinkedHashMap<String, ByteArray>()
        ZipFile(built.cacheFile).use { zf ->
            for (mod in MODULE_NAMES) {
                val e = zf.getEntry(mod) ?: continue
                modBytesMap[mod] = zf.getInputStream(e).use { it.readBytes() }
            }
        }
        val fullMtzBytes = built.cacheFile.readBytes()

        // Build clean .mrm + subResources inside apps/com.android.thememanager/ef/MIUI/theme/.data/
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
                put("onlineId", "")
                put("productId", "")
                put("assemblyId", "")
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
            put("onlineId", "")
            put("productId", "")
            put("assemblyId", "")
            put("moduleCode", "theme")
            put("platform", 15)
            put("version", 1)
            put("uiVersion", 15)
            put("size", fullMtzBytes.size)
            put("downloadTime", nowMs)
            put("modifyTime", nowMs)
            put("contentPath", "$devDataBase/content/theme/$CUSTOM_ID.mrc")
            put("metaPath", "$devDataBase/meta/theme/$CUSTOM_ID.mrm")
            put("titles", JSONObject().apply {
                put("default", "HyperOS 4 Việt Hoá (DNT)")
                put("vi_VN", "HyperOS 4 Việt Hoá (DNT)")
                put("en_US", "HyperOS 4 Vietnamese (DNT)")
            })
            put("authors", JSONObject().put("default", "DNT"))
            put("subResources", subArr)
        }
        injectedEntries["$efBase/content/theme/$CUSTOM_ID.mrc"] = fullMtzBytes
        injectedEntries["$efBase/meta/theme/$CUSTOM_ID.mrm"] = mainMrm.toString(2).toByteArray(StandardCharsets.UTF_8)

        // Rebuild TAR keeping all existing entries (replacing any old CUSTOM_ID paths) + appending injectedEntries
        val patchedBakFile = File(stageDir, "patched_themes.bak")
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
            // End-of-archive: two 512-byte zero blocks
            tarOut.write(ByteArray(1024))
            if (tarOut is DeflaterOutputStream) {
                tarOut.finish()
            }
            tarOut.flush()
        }

        // Write patched .bak back over the exact original backup file + sync descript.xml size if present
        val pushLog = File(stageDir, "bak_push.txt")
        val pushScript = File(stageDir, "push_bak.sh")
        val newSize = patchedBakFile.length()
        pushScript.writeText(
            "#!/system/bin/sh\n" +
                "exec > '${pushLog.absolutePath}' 2>&1\n" +
                "cp -f '${patchedBakFile.absolutePath}' '$deviceBakPath'\n" +
                "chmod 644 '$deviceBakPath' 2>/dev/null || true\n" +
                "cmd jobscheduler cancel com.android.thememanager 2>/dev/null || true\n" +
                "cmd appops set com.android.thememanager RUN_IN_BACKGROUND ignore 2>/dev/null || true\n" +
                "cmd appops set com.android.thememanager RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true\n" +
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
            diagnosticLog = "BAK=$folderName/$bakName (entries=${existingEntries.size}+${injectedEntries.size}, cmp=$compressed, sample=[$entryNamesSample]) | $pushOut".take(550)
        )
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
            } else {
                ByteArray(0)
            }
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
