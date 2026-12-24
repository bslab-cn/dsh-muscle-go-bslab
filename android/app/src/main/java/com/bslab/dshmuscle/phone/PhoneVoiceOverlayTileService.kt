package com.bslab.dshmuscle.phone

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * 系统下拉控制中心快捷磁贴「AI 语音球」：
 * 不用时一键收起悬浮语音球（后台控机保活不受影响），需要说话时下拉点一下秒呼出。
 */
class PhoneVoiceOverlayTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        PhoneControlBridge.toggleOverlayFromSystem(this)
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val active = PhoneControlBridge.isOverlayVisibleSetting(this) &&
            PhoneControlBridge.isOverlayPermissionGranted(this)
        tile.label = "AI 语音球"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (active) "显示中" else "已隐藏"
        }
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    companion object {
        fun requestRefresh(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, PhoneVoiceOverlayTileService::class.java))
            }
        }
    }
}
