package com.dnt.hyperos4viethoa.translate

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.dnt.hyperos4viethoa.BuildConfig
import com.dnt.hyperos4viethoa.data.AppPrefs
import com.dnt.hyperos4viethoa.data.DictionaryRepository

class HyperOsTranslateAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: HyperOsTranslateAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null

        fun refreshNow() {
            instance?.scheduleScan(0L)
        }
    }

    private var windowManager: WindowManager? = null
    private var overlayView: TranslationOverlayView? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val scanRunnable = Runnable { performScan() }
    private var currentPackage: String = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        DictionaryRepository.ensureLoaded(this)
        setupOverlay()
        scheduleScan(100L)
    }

    private fun setupOverlay() {
        if (overlayView != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val view = TranslationOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        try {
            windowManager?.addView(view, params)
            overlayView = view
        } catch (_: Exception) {
            overlayView = null
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: ""
        if (pkg.isNotEmpty()) {
            currentPackage = pkg
        }

        if (!AppPrefs.isOverlayEnabled(this)) {
            overlayView?.clearPatches()
            return
        }

        // Never overlay on our own app
        if (currentPackage == BuildConfig.APPLICATION_ID) {
            overlayView?.clearPatches()
            return
        }

        val allApps = AppPrefs.isTranslateAllApps(this)
        if (!allApps && currentPackage.isNotEmpty()) {
            val allowed = AppPrefs.getEnabledPackages(this)
            if (!allowed.contains(currentPackage)) {
                overlayView?.clearPatches()
                return
            }
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                // Hide momentarily during fast scroll to prevent ghosting, redraw immediately after
                overlayView?.clearPatches()
                scheduleScan(130L)
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                scheduleScan(75L)
            }
        }
    }

    private fun scheduleScan(delayMs: Long) {
        mainHandler.removeCallbacks(scanRunnable)
        mainHandler.postDelayed(scanRunnable, delayMs)
    }

    private fun performScan() {
        val view = overlayView ?: return
        if (!AppPrefs.isOverlayEnabled(this)) {
            view.clearPatches()
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            view.clearPatches()
            return
        }

        val rootPkg = root.packageName?.toString() ?: currentPackage
        if (rootPkg == BuildConfig.APPLICATION_ID) {
            view.clearPatches()
            root.recycle()
            return
        }

        val allApps = AppPrefs.isTranslateAllApps(this)
        if (!allApps && rootPkg.isNotEmpty() && !AppPrefs.getEnabledPackages(this).contains(rootPkg)) {
            view.clearPatches()
            root.recycle()
            return
        }

        val mode = AppPrefs.getTranslateMode(this)
        val alpha = AppPrefs.getOverlayAlpha(this)
        val patches = ArrayList<TranslatedPatch>(32)

        try {
            collectPatches(root, mode, patches, 0)
        } finally {
            try {
                root.recycle()
            } catch (_: Exception) {
            }
        }

        view.updatePatches(patches, alpha)
    }

    private fun collectPatches(
        node: AccessibilityNodeInfo,
        mode: Int,
        out: MutableList<TranslatedPatch>,
        depth: Int
    ) {
        if (depth > 28 || out.size >= 80) return
        if (!node.isVisibleToUser) return

        val rawText = node.text?.toString()?.trim()
        if (!rawText.isNullOrEmpty()) {
            val translated = DictionaryRepository.translate(rawText, mode)
            if (translated != null && translated != rawText) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() >= 24 && rect.height() >= 18 && rect.top >= 0) {
                    out.add(TranslatedPatch(rect, translated))
                }
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            try {
                collectPatches(child, mode, out, depth + 1)
            } finally {
                try {
                    child.recycle()
                } catch (_: Exception) {
                }
            }
        }
    }

    override fun onInterrupt() {
        overlayView?.clearPatches()
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(scanRunnable)
        overlayView?.let {
            try {
                windowManager?.removeView(it)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        instance = null
    }
}
