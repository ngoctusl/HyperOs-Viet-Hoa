package com.dnt.hyperos4viethoa.data

import android.content.Context
import org.json.JSONObject
import java.util.Locale

data class DictEntry(
    val source: String,
    val target: String,
    val isCustom: Boolean
)

object DictionaryRepository {
    private val builtInExact = HashMap<String, String>()
    private val builtInLower = HashMap<String, String>()
    private val customExact = LinkedHashMap<String, String>()
    private val customLower = HashMap<String, String>()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                val raw = context.assets.open("hyperos4_vi_dict.json")
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next().trim()
                    val v = obj.optString(k, "").trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        builtInExact[k] = v
                        builtInLower[k.lowercase(Locale.ROOT)] = v
                    }
                }
            } catch (_: Exception) {
            }
            reloadCustom(context)
            loaded = true
        }
    }

    fun reloadCustom(context: Context) {
        synchronized(this) {
            customExact.clear()
            customLower.clear()
            val saved = AppPrefs.getCustomDictionary(context)
            for ((k, v) in saved) {
                customExact[k] = v
                customLower[k.lowercase(Locale.ROOT)] = v
            }
        }
    }

    fun putCustomEntry(context: Context, source: String, target: String) {
        val s = source.trim()
        val t = target.trim()
        if (s.isEmpty() || t.isEmpty()) return
        synchronized(this) {
            customExact[s] = t
            customLower[s.lowercase(Locale.ROOT)] = t
            AppPrefs.saveCustomDictionary(context, customExact)
        }
    }

    fun removeCustomEntry(context: Context, source: String) {
        synchronized(this) {
            customExact.remove(source)
            customLower.remove(source.lowercase(Locale.ROOT))
            AppPrefs.saveCustomDictionary(context, customExact)
        }
    }

    fun importCustomJson(context: Context, jsonText: String): Int {
        val obj = JSONObject(jsonText)
        var count = 0
        synchronized(this) {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next().trim()
                val v = obj.optString(k, "").trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    customExact[k] = v
                    customLower[k.lowercase(Locale.ROOT)] = v
                    count++
                }
            }
            AppPrefs.saveCustomDictionary(context, customExact)
        }
        return count
    }

    fun exportCustomJson(context: Context): String {
        ensureLoaded(context)
        val obj = JSONObject()
        synchronized(this) {
            for ((k, v) in customExact) {
                obj.put(k, v)
            }
        }
        return obj.toString(2)
    }

    fun getAllEntries(context: Context, query: String = ""): List<DictEntry> {
        ensureLoaded(context)
        val q = query.trim().lowercase(Locale.ROOT)
        val list = ArrayList<DictEntry>()
        synchronized(this) {
            for ((k, v) in customExact) {
                if (q.isEmpty() || k.lowercase(Locale.ROOT).contains(q) || v.lowercase(Locale.ROOT).contains(q)) {
                    list.add(DictEntry(k, v, true))
                }
            }
            for ((k, v) in builtInExact) {
                if (customExact.containsKey(k)) continue
                if (q.isEmpty() || k.lowercase(Locale.ROOT).contains(q) || v.lowercase(Locale.ROOT).contains(q)) {
                    list.add(DictEntry(k, v, false))
                }
            }
        }
        return list.sortedWith(compareByDescending<DictEntry> { it.isCustom }.thenBy { it.source })
    }

    fun totalCount(context: Context): Int {
        ensureLoaded(context)
        return builtInExact.size + customExact.size
    }

    fun customCount(context: Context): Int {
        ensureLoaded(context)
        return customExact.size
    }

    /**
     * Fast offline lookup for Accessibility UI nodes.
     * mode: 0 = CN + EN, 1 = CN only, 2 = EN only
     */
    fun translate(text: String, mode: Int): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > 140) return null

        val hasCjk = containsCjk(trimmed)
        if (mode == 1 && !hasCjk) return null
        if (mode == 2 && hasCjk) return null

        // 1. Exact match (custom takes precedence)
        customExact[trimmed]?.let { return it }
        builtInExact[trimmed]?.let { return it }

        // 2. Case-insensitive match
        val lower = trimmed.lowercase(Locale.ROOT)
        customLower[lower]?.let { return it }
        builtInLower[lower]?.let { return it }

        // 3. Strip trailing colon or punctuation (e.g., "WLAN:" or "设置：")
        val cleaned = trimmed.trimEnd(':', '：', ' ', '.', '。', '>', '›')
        if (cleaned.length != trimmed.length && cleaned.isNotEmpty()) {
            val cleanedLower = cleaned.lowercase(Locale.ROOT)
            val hit = customExact[cleaned]
                ?: builtInExact[cleaned]
                ?: customLower[cleanedLower]
                ?: builtInLower[cleanedLower]
            if (hit != null) {
                val suffix = trimmed.substring(cleaned.length)
                return hit + suffix
            }
        }

        return null
    }

    private fun containsCjk(s: String): Boolean {
        for (ch in s) {
            val code = ch.code
            if (code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF) return true
        }
        return false
    }
}
