package com.autowork.voice.triggers

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.autowork.voice.R
import com.autowork.voice.recorder.LivePhase
import com.autowork.voice.recorder.RecordingStateHolder
import com.autowork.voice.util.Formatters

class QuickRecordWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        for (widgetId in appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, widgetId)
        }
    }

    companion object {
        fun requestUpdate(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, QuickRecordWidgetProvider::class.java),
            )
            if (ids.isEmpty()) return
            for (id in ids) {
                updateSingleWidget(context, manager, id)
            }
        }

        private fun updateSingleWidget(
            context: Context,
            manager: AppWidgetManager,
            widgetId: Int,
        ) {
            val state = RecordingStateHolder.state.value
            val views = RemoteViews(context.packageName, R.layout.widget_quick_record)

            val clickIntent = Intent(context, QuickRecordActivity::class.java).apply {
                action = QuickRecordActivity.ACTION_QUICK_TOGGLE
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val clickPi = PendingIntent.getActivity(
                context,
                widgetId,
                clickIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, clickPi)

            when (state.phase) {
                LivePhase.IDLE -> {
                    views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_idle)
                    views.setImageViewResource(R.id.widget_icon, R.drawable.ic_mic)
                    views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_idle_title))
                    views.setTextViewText(R.id.widget_subtitle, context.getString(R.string.widget_idle_sub))
                }
                LivePhase.RECORDING -> {
                    views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_recording)
                    views.setImageViewResource(R.id.widget_icon, R.drawable.ic_stop)
                    views.setTextViewText(
                        R.id.widget_title,
                        "录音中 · ${Formatters.formatDuration(state.elapsedSec)}",
                    )
                    views.setTextViewText(
                        R.id.widget_subtitle,
                        "第 ${state.segmentIndex} 段 · 点击停止保存",
                    )
                }
                LivePhase.PAUSED, LivePhase.PAUSED_BY_CALL -> {
                    views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_recording)
                    views.setImageViewResource(R.id.widget_icon, R.drawable.ic_stop)
                    views.setTextViewText(
                        R.id.widget_title,
                        "已暂停 · ${Formatters.formatDuration(state.elapsedSec)}",
                    )
                    views.setTextViewText(R.id.widget_subtitle, "点击停止并保存")
                }
                LivePhase.MERGING -> {
                    views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_idle)
                    views.setImageViewResource(R.id.widget_icon, R.drawable.ic_mic)
                    views.setTextViewText(R.id.widget_title, "正在合并分段…")
                    views.setTextViewText(R.id.widget_subtitle, "即将进入后台上传")
                }
            }

            manager.updateAppWidget(widgetId, views)
        }
    }
}
