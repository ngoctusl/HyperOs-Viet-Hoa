package com.dnt.hyperos4viethoa.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

object AppPrefs {
    private const val PREF_NAME = "hyperos4_viethoa_prefs"

    private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
    private const val KEY_TRANSLATE_MODE = "translate_mode" // 0 = CN+EN, 1 = CN only, 2 = EN only
    private const val KEY_TRANSLATE_ALL_APPS = "translate_all_apps"
    private const val KEY_OVERLAY_ALPHA = "overlay_alpha" // 200..255
    private const val KEY_CUSTOM_DICT = "custom_dict_json"
    private const val KEY_ENABLED_PACKAGES = "enabled_packages"
    private const val KEY_AUTO_DOWNLOAD_UPDATE = "auto_download_update"

    val DEFAULT_SYSTEM_PACKAGES = linkedSetOf(
        "com.android.settings",
        "com.android.systemui",
        "com.miui.securitycenter",
        "com.miui.home",
        "com.android.updater",
        "com.android.thememanager",
        "com.miui.powerkeeper",
        "com.miui.aod",
        "com.android.phone",
        "com.android.incallui",
        "com.android.contacts",
        "com.miui.gallery",
        "com.android.fileexplorer",
        "com.miui.weather2",
        "com.miui.packageinstaller",
        "com.xiaomi.account",
        "com.miui.cloudservice",
        "com.android.permissioncontroller",
        "com.lbe.security.miui"
    )

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isOverlayEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_OVERLAY_ENABLED, true)

    fun setOverlayEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_OVERLAY_ENABLED, enabled).apply()
    }

    fun getTranslateMode(context: Context): Int =
        prefs(context).getInt(KEY_TRANSLATE_MODE, 0)

    fun setTranslateMode(context: Context, mode: Int) {
        prefs(context).edit().putInt(KEY_TRANSLATE_MODE, mode.coerceIn(0, 2)).apply()
    }

    fun isTranslateAllApps(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TRANSLATE_ALL_APPS, false)

    fun setTranslateAllApps(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TRANSLATE_ALL_APPS, enabled).apply()
    }

    fun getOverlayAlpha(context: Context): Int =
        prefs(context).getInt(KEY_OVERLAY_ALPHA, 242)

    fun setOverlayAlpha(context: Context, alpha: Int) {
        prefs(context).edit().putInt(KEY_OVERLAY_ALPHA, alpha.coerceIn(190, 255)).apply()
    }

    fun getEnabledPackages(context: Context): Set<String> {
        return prefs(context).getStringSet(KEY_ENABLED_PACKAGES, null) ?: DEFAULT_SYSTEM_PACKAGES
    }

    fun setEnabledPackages(context: Context, pkgs: Set<String>) {
        prefs(context).edit().putStringSet(KEY_ENABLED_PACKAGES, pkgs).apply()
    }

    fun getCustomDictionary(context: Context): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        val raw = prefs(context).getString(KEY_CUSTOM_DICT, null) ?: return map
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "")
                if (k.isNotBlank() && v.isNotBlank()) {
                    map[k] = v
                }
            }
        } catch (_: Exception) {
        }
        return map
    }

    fun saveCustomDictionary(context: Context, map: Map<String, String>) {
        val obj = JSONObject()
        for ((k, v) in map) {
            if (k.isNotBlank() && v.isNotBlank()) {
                obj.put(k.trim(), v.trim())
            }
        }
        prefs(context).edit().putString(KEY_CUSTOM_DICT, obj.toString()).apply()
    }

    fun isAutoDownloadUpdateEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_DOWNLOAD_UPDATE, true)

    fun setAutoDownloadUpdateEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_DOWNLOAD_UPDATE, enabled).apply()
    }
}
