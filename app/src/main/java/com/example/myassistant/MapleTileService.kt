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

// Quick Settings tile: one tap turns Voice Lock on or off.
class MapleVoiceLockTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val next = !VoiceProfileManager.isVoiceLockEnabled(this)
        VoiceProfileManager.setVoiceLockEnabled(this, next)
        ActionHistoryStore.log(
            this,
            "Quick Settings",
            if (next) "Voice Lock ON" else "Voice Lock OFF"
        )
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val on = VoiceProfileManager.isVoiceLockEnabled(this)
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Maple Voice Lock"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (on) "Voice Lock ON" else "Voice Lock OFF"
        }
        tile.updateTile()
    }
}

// Quick Settings tile: one tap starts a live talk session with Maple.
class MapleTalkTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let { tile ->
            tile.state = Tile.STATE_INACTIVE
            tile.label = "Talk to Maple"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = "Start voice chat"
            }
            tile.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        try {
            val intent = android.content.Intent(this, FloatingAssistantService::class.java).apply {
                action = FloatingAssistantService.ACTION_START_LIVE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            ActionHistoryStore.log(this, "Quick Settings", "Talk to Maple")
        } catch (ignored: Exception) {
        }
    }
}
