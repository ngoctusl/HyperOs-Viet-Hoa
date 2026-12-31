package com.dnt.hyperos4viethoa.theme

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

/**
 * Pure-Kotlin binary Android resources.arsc string extractor.
 * Scans the actual installed system APKs on the user's HyperOS 4 device
 * (no root needed) to extract exact (resourceName -> stringValue) pairs.
 */
object ArscStringExtractor {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_TABLE_TYPE = 0x0002
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200
    private const val RES_TABLE_TYPE_TYPE = 0x0201
    private const val FLAG_UTF8 = 1 shl 8
    private const val TYPE_STRING = 0x03
    private const val FLAG_COMPLEX = 0x0001
    private const val FLAG_COMPACT = 0x0008
    private const val FLAG_SPARSE = 0x01
    private const val FLAG_OFFSET16 = 0x02

    fun extractStringsFromPackage(context: Context, packageName: String): Map<String, String> {
        val apkPath = resolveApkPath(context, packageName) ?: return emptyMap()
        return extractStringsFromApk(File(apkPath))
    }

    private fun resolveApkPath(context: Context, packageName: String): String? {
        if (packageName == "framework-res") {
            val f = File("/system/framework/framework-res.apk")
            if (f.exists() && f.canRead()) return f.absolutePath
        }
        if (packageName == "framework-miui-res") {
            val candidates = listOf(
                "/system_ext/framework/framework-ext-res.apk",
                "/system/framework/framework-ext-res.apk",
                "/product/overlay/framework-miui-res.apk",
                "/system/app/miui/miui.apk",
                "/system_ext/app/miui/miui.apk"
            )
            for (c in candidates) {
                val f = File(c)
                if (f.exists() && f.canRead()) return f.absolutePath
            }
        }
        return try {
            val ai = context.packageManager.getApplicationInfo(packageName, 0)
            ai.sourceDir
        } catch (_: Throwable) {
            null
        }
    }

    fun extractStringsFromApk(apkFile: File): Map<String, String> {
        if (!apkFile.exists() || !apkFile.canRead()) return emptyMap()
        return try {
            ZipFile(apkFile).use { zip ->
                val entry = zip.getEntry("resources.arsc") ?: return emptyMap()
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                parseArsc(bytes)
            }
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun parseArsc(data: ByteArray): Map<String, String> {
        val result = LinkedHashMap<String, String>(512)
        if (data.size < 12) return result
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

        val tableType = buf.getShort(0).toInt() and 0xFFFF
        if (tableType != RES_TABLE_TYPE) return result
        val tableHeaderSize = buf.getShort(2).toInt() and 0xFFFF
        val tableSize = buf.getInt(4).coerceAtMost(data.size)

        var globalPool: List<String> = emptyList()
        var pos = tableHeaderSize

        while (pos + 8 <= tableSize) {
            val chunkType = buf.getShort(pos).toInt() and 0xFFFF
            val headerSize = buf.getShort(pos + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(pos + 4)
            if (chunkSize <= 0 || pos + chunkSize > tableSize) break

            when (chunkType) {
                RES_STRING_POOL_TYPE -> {
                    globalPool = parseStringPool(data, buf, pos)
                }
                RES_TABLE_PACKAGE_TYPE -> {
                    parsePackageChunk(data, buf, pos, headerSize, chunkSize, globalPool, result)
                }
            }
            pos += chunkSize
        }
        return result
    }

    private fun parsePackageChunk(
        data: ByteArray,
        buf: ByteBuffer,
        pkgStart: Int,
        pkgHeaderSize: Int,
        pkgSize: Int,
        globalPool: List<String>,
        out: MutableMap<String, String>
    ) {
        if (globalPool.isEmpty()) return
        val pkgEnd = pkgStart + pkgSize
        val typeStringsOffset = buf.getInt(pkgStart + 268)
        val keyStringsOffset = buf.getInt(pkgStart + 276)

        val typeNames = if (typeStringsOffset > 0 && pkgStart + typeStringsOffset + 28 <= pkgEnd) {
            parseStringPool(data, buf, pkgStart + typeStringsOffset)
        } else emptyList()

        val keyNames = if (keyStringsOffset > 0 && pkgStart + keyStringsOffset + 28 <= pkgEnd) {
            parseStringPool(data, buf, pkgStart + keyStringsOffset)
        } else emptyList()

        if (typeNames.isEmpty() || keyNames.isEmpty()) return

        // Find 1-based typeId for "string"
        val stringTypeId = typeNames.indexOfFirst { it == "string" } + 1
        if (stringTypeId <= 0) return

        var pos = pkgStart + pkgHeaderSize
        while (pos + 8 <= pkgEnd) {
            val chunkType = buf.getShort(pos).toInt() and 0xFFFF
            val headerSize = buf.getShort(pos + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(pos + 4)
            if (chunkSize <= 0 || pos + chunkSize > pkgEnd) break

            if (chunkType == RES_TABLE_TYPE_TYPE) {
                val typeId = data[pos + 8].toInt() and 0xFF
                if (typeId == stringTypeId) {
                    val flags = data[pos + 9].toInt() and 0xFF
                    val entryCount = buf.getInt(pos + 12)
                    val entriesStart = buf.getInt(pos + 16)
                    // Check language config (prefer default "" or "en" locale)
                    val lang0 = data[pos + 28].toInt() and 0xFF
                    val lang1 = data[pos + 29].toInt() and 0xFF
                    val isDefaultOrEn = (lang0 == 0 && lang1 == 0) ||
                        (lang0 == 'e'.code && lang1 == 'n'.code)

                    if (isDefaultOrEn && entryCount > 0 && entryCount < 200_000) {
                        val offsetsBase = pos + headerSize
                        val dataBase = pos + entriesStart
                        val isSparse = (flags and FLAG_SPARSE) != 0
                        val isOffset16 = (flags and FLAG_OFFSET16) != 0

                        for (i in 0 until entryCount) {
                            val entryOffset: Int = if (isSparse) {
                                val offPos = offsetsBase + i * 4
                                if (offPos + 4 > pos + chunkSize) break
                                val raw = buf.getShort(offPos + 2).toInt() and 0xFFFF
                                if (raw == 0xFFFF) -1 else raw * 4
                            } else if (isOffset16) {
                                val offPos = offsetsBase + i * 2
                                if (offPos + 2 > pos + chunkSize) break
                                val raw = buf.getShort(offPos).toInt() and 0xFFFF
                                if (raw == 0xFFFF) -1 else raw * 4
                            } else {
                                val offPos = offsetsBase + i * 4
                                if (offPos + 4 > pos + chunkSize) break
                                buf.getInt(offPos)
                            }
                            if (entryOffset < 0) continue

                            val ePos = dataBase + entryOffset
                            if (ePos + 8 > pos + chunkSize) continue

                            val entryFlags = buf.getShort(ePos + 2).toInt() and 0xFFFF
                            if ((entryFlags and FLAG_COMPACT) != 0) {
                                val keyIdx = buf.getShort(ePos).toInt() and 0xFFFF
                                val valType = (entryFlags shr 8) and 0xFF
                                val valData = buf.getInt(ePos + 4)
                                if (valType == TYPE_STRING && keyIdx in keyNames.indices && valData in globalPool.indices) {
                                    val k = keyNames[keyIdx]
                                    val v = globalPool[valData].trim()
                                    if (k.isNotEmpty() && v.isNotEmpty() && (!out.containsKey(k) || (lang0 == 0 && lang1 == 0))) {
                                        out[k] = v
                                    }
                                }
                            } else if ((entryFlags and FLAG_COMPLEX) == 0) {
                                val keyIdx = buf.getInt(ePos + 4)
                                if (ePos + 16 > pos + chunkSize) continue
                                val valType = data[ePos + 11].toInt() and 0xFF
                                val valData = buf.getInt(ePos + 12)
                                if (valType == TYPE_STRING && keyIdx in keyNames.indices && valData in globalPool.indices) {
                                    val k = keyNames[keyIdx]
                                    val v = globalPool[valData].trim()
                                    if (k.isNotEmpty() && v.isNotEmpty() && (!out.containsKey(k) || (lang0 == 0 && lang1 == 0))) {
                                        out[k] = v
                                    }
                                }
                            }
                        }
                    }
                }
            }
            pos += chunkSize
        }
    }

    private fun parseStringPool(data: ByteArray, buf: ByteBuffer, start: Int): List<String> {
        val stringCount = buf.getInt(start + 8)
        if (stringCount <= 0 || stringCount > 300_000) return emptyList()
        val flags = buf.getInt(start + 16)
        val stringsStart = buf.getInt(start + 20)
        val isUtf8 = (flags and FLAG_UTF8) != 0

        val offsetsBase = start + 28
        val dataBase = start + stringsStart
        val list = ArrayList<String>(stringCount)

        for (i in 0 until stringCount) {
            val off = buf.getInt(offsetsBase + i * 4)
            var p = dataBase + off
            if (p < 0 || p >= data.size) {
                list.add("")
                continue
            }
            try {
                if (isUtf8) {
                    // Skip UTF-16 char length (1 or 2 bytes)
                    val u16Len = data[p].toInt() and 0xFF
                    p += if ((u16Len and 0x80) != 0) 2 else 1
                    // Read UTF-8 byte length (1 or 2 bytes)
                    var byteLen = data[p].toInt() and 0xFF
                    if ((byteLen and 0x80) != 0) {
                        byteLen = ((byteLen and 0x7F) shl 8) or (data[p + 1].toInt() and 0xFF)
                        p += 2
                    } else {
                        p += 1
                    }
                    if (byteLen < 0 || p + byteLen > data.size) {
                        list.add("")
                    } else {
                        list.add(String(data, p, byteLen, StandardCharsets.UTF_8))
                    }
                } else {
                    var charLen = buf.getShort(p).toInt() and 0xFFFF
                    if ((charLen and 0x8000) != 0) {
                        charLen = ((charLen and 0x7FFF) shl 16) or (buf.getShort(p + 2).toInt() and 0xFFFF)
                        p += 4
                    } else {
                        p += 2
                    }
                    val byteLen = charLen * 2
                    if (byteLen < 0 || p + byteLen > data.size) {
                        list.add("")
                    } else {
                        list.add(String(data, p, byteLen, StandardCharsets.UTF_16LE))
                    }
                }
            } catch (_: Throwable) {
                list.add("")
            }
        }
        return list
    }
}
