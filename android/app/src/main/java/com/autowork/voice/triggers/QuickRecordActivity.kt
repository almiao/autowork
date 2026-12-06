package com.autowork.voice.triggers

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.autowork.voice.recorder.LivePhase
import com.autowork.voice.recorder.RecordingForegroundService
import com.autowork.voice.recorder.RecordingStateHolder
import com.autowork.voice.ui.MainActivity

/**
 * Transparent, zero-animation trampoline Activity.
 *
 * On Android 14/15 & Honor MagicOS, starting a microphone ForegroundService from a Home Widget,
 * Quick Settings Tile, or Launcher Shortcut requires a foreground Activity context. This trampoline
 * launches silently, starts/stops the recording service in <50ms, and finishes immediately without
 * interrupting what the user was doing (works over the lock screen as well).
 */
class QuickRecordActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val action = intent?.action ?: ACTION_QUICK_TOGGLE
        val currentPhase = RecordingStateHolder.state.value.phase

        // Stopping an active recording does not need microphone permission check
        if (action == ACTION_QUICK_TOGGLE && currentPhase != LivePhase.IDLE) {
            RecordingForegroundService.stop(this)
            Toast.makeText(applicationContext, "录音已停止，正在保存", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val hasAudioPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasAudioPermission) {
            val mainIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_AUTO_START_AFTER_PERMISSION, true)
            }
            startActivity(mainIntent)
            finish()
            return
        }

        when (action) {
            ACTION_QUICK_START -> {
                if (currentPhase == LivePhase.IDLE) {
                    RecordingForegroundService.start(this)
                    Toast.makeText(applicationContext, "已开始熄屏安全录音", Toast.LENGTH_SHORT).show()
                }
            }
            else -> {
                RecordingForegroundService.toggle(this)
                val msg = if (currentPhase == LivePhase.IDLE) "已开始熄屏安全录音" else "录音已停止"
                Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
            }
        }

        finish()
    }

    companion object {
        const val ACTION_QUICK_TOGGLE = "com.autowork.voice.action.QUICK_TOGGLE"
        const val ACTION_QUICK_START = "com.autowork.voice.action.QUICK_START"
    }
}
