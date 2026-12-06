package com.autowork.voice.triggers

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.autowork.voice.R
import com.autowork.voice.recorder.LivePhase
import com.autowork.voice.recorder.RecordingStateHolder
import com.autowork.voice.util.Formatters

/**
 * Quick Settings Tile in the Android / MagicOS control center.
 * One tap starts or stops screen-off recording even directly from the lock screen.
 */
class QuickRecordTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileVisualState()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, QuickRecordActivity::class.java).apply {
            action = QuickRecordActivity.ACTION_QUICK_TOGGLE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                301,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun syncTileVisualState() {
        val tile = qsTile ?: return
        val live = RecordingStateHolder.state.value

        when (live.phase) {
            LivePhase.IDLE -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = getString(R.string.tile_quick_record)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "点击开录"
                }
            }
            LivePhase.RECORDING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "录音中"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = Formatters.formatDuration(live.elapsedSec)
                }
            }
            LivePhase.PAUSED, LivePhase.PAUSED_BY_CALL -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "已暂停"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = Formatters.formatDuration(live.elapsedSec)
                }
            }
            LivePhase.MERGING -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.label = "合并中…"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "保存音频"
                }
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestListeningState(context: Context) {
            runCatching {
                TileService.requestListeningState(
                    context,
                    ComponentName(context, QuickRecordTileService::class.java),
                )
            }
        }
    }
}
