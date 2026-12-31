package com.dnt.hyperos4viethoa.adb

import android.app.ActivityManager
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Applies real system-wide locale (vi-VN or en-US) via ActivityManager.getService().updatePersistentConfiguration()
 * once android.permission.CHANGE_CONFIGURATION is granted by our built-in ADB shell.
 * This is the exact mechanism used by MoreLocale 2 / SetEdit on Android 14-17 (HyperOS 4).
 */
object SystemLocaleApplier {

    fun applySystemLocale(languageTag: String): Result<String> {
        return try {
            val primary = Locale.forLanguageTag(languageTag)
            val fallback = if (languageTag.startsWith("vi", ignoreCase = true)) {
                Locale.US
            } else {
                Locale.forLanguageTag("zh-CN")
            }

            val amClass = ActivityManager::class.java
            val getService = amClass.getMethod("getService")
            val iActivityManager = getService.invoke(null)
                ?: return Result.failure(IllegalStateException("ActivityManager.getService() returned null"))

            val getConfig = iActivityManager.javaClass.getMethod("getConfiguration")
            val config = getConfig.invoke(iActivityManager) as? Configuration
                ?: return Result.failure(IllegalStateException("getConfiguration() returned null"))

            val newConfig = Configuration(config)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                newConfig.setLocales(LocaleList(primary, fallback))
            } else {
                @Suppress("DEPRECATION")
                newConfig.locale = primary
            }

            // Set hidden field userSetLocale = true so Android persists the locale change
            try {
                val field = Configuration::class.java.getDeclaredField("userSetLocale")
                field.isAccessible = true
                field.setBoolean(newConfig, true)
            } catch (_: Throwable) {
            }

            val updateMethod = try {
                iActivityManager.javaClass.getMethod("updatePersistentConfiguration", Configuration::class.java)
            } catch (_: NoSuchMethodException) {
                iActivityManager.javaClass.getMethod("updateConfiguration", Configuration::class.java)
            }
            updateMethod.invoke(iActivityManager, newConfig)

            Result.success("updatePersistentConfiguration($languageTag) OK")
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            Result.failure(IllegalStateException("${cause.javaClass.simpleName}: ${cause.message}"))
        }
    }
}
