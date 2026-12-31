package com.example.myassistant

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

// Quick Settings tile: one tap turns Stealth mode on or off.
class MapleTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val next = !ConversationManager.isStealthModeOn(this)
        ConversationManager.setStealthMode(this, next)
        ActionHistoryStore.log(
            this,
            "Quick Settings",
            if (next) "Stealth mode ON" else "Stealth mode OFF"
        )
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val on = ConversationManager.isStealthModeOn(this)
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Maple Stealth"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (on) "Stealth ON" else "Stealth OFF"
        }
        tile.updateTile()
    }
}
