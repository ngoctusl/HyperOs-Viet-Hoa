package com.dnt.hyperos4viethoa.translate

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.dnt.hyperos4viethoa.data.AppPrefs

class TranslateTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val next = !AppPrefs.isOverlayEnabled(this)
        AppPrefs.setOverlayEnabled(this, next)
        HyperOsTranslateAccessibilityService.refreshNow()
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val enabled = AppPrefs.isOverlayEnabled(this)
        val running = HyperOsTranslateAccessibilityService.isRunning()
        tile.label = "Việt hoá OS 4"
        tile.state = when {
            !running -> Tile.STATE_UNAVAILABLE
            enabled -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
