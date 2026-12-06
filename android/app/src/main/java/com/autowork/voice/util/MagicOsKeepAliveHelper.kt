package com.autowork.voice.util

import android.annotation.SuppressLint
import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.autowork.voice.R
import com.autowork.voice.triggers.QuickRecordTileService
import com.autowork.voice.triggers.QuickRecordWidgetProvider

/**
 * Helper utilities for Honor MagicOS background durability and one-tap shortcut/widget pinning.
 */
object MagicOsKeepAliveHelper {

    fun isHonorOrHuaweiDevice(): Boolean {
        val brand = Build.BRAND.lowercase()
        val manufacturer = Build.MANUFACTURER.lowercase()
        return brand.contains("honor") ||
            manufacturer.contains("honor") ||
            brand.contains("huawei") ||
            manufacturer.contains("huawei")
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    @SuppressLint("BatteryLife")
    fun requestIgnoreBatteryOptimizationIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    fun openAppDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    /**
     * Prompts the launcher to pin the Quick Record home-screen widget directly.
     * Returns true if the request was accepted by the launcher.
     */
    fun requestPinHomeWidget(context: Context): Boolean {
        val appWidgetManager = AppWidgetManager.getInstance(context)
        if (!appWidgetManager.isRequestPinAppWidgetSupported) return false
        val provider = ComponentName(context, QuickRecordWidgetProvider::class.java)
        return runCatching {
            appWidgetManager.requestPinAppWidget(provider, null, null)
        }.getOrDefault(false)
    }

    /**
     * On Android 13+ (API 33+), prompts the system dialog to add the Quick Settings Tile
     * directly to the Control Center without hunting through system menus.
     */
    fun requestAddQuickSettingsTile(
        context: Context,
        onResult: (String) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            onResult("请从屏幕右上角下拉控制中心 → 编辑快捷开关 → 手动添加「闪录」")
            return
        }
        val sbm = context.getSystemService(StatusBarManager::class.java)
        if (sbm == null) {
            onResult("请下拉控制中心手动添加「闪录」磁贴")
            return
        }
        runCatching {
            sbm.requestAddTileService(
                ComponentName(context, QuickRecordTileService::class.java),
                context.getString(R.string.tile_quick_record),
                Icon.createWithResource(context, R.drawable.ic_mic),
                context.mainExecutor,
            ) { resultCode ->
                val msg = when (resultCode) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "已添加「闪录」到控制中心"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "控制中心已包含「闪录」"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "已取消添加"
                    else -> "如未弹出确认框，请下拉控制中心 → 编辑快捷开关手动添加"
                }
                onResult(msg)
            }
        }.onFailure {
            onResult("请下拉控制中心 → 编辑快捷开关 → 手动添加「闪录」")
        }
    }

    /**
     * Attempts to open Honor MagicOS / Huawei System Manager -> App Launch Management
     * (应用启动管理 -> 关闭自动管理，开启允许自启动/关联启动/后台活动).
     */
    fun openMagicOsAutoStartSettings(context: Context): Boolean {
        val candidates = listOf(
            ComponentName(
                "com.hihonor.systemmanager",
                "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            ),
            ComponentName(
                "com.hihonor.systemmanager",
                "com.hihonor.systemmanager.optimize.bootstart.BootStartActivity",
            ),
            ComponentName(
                "com.hihonor.systemmanager",
                "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity",
            ),
            ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            ),
            ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
            ),
        )

        for (component in candidates) {
            val intent = Intent().apply {
                this.component = component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent.resolveActivity(context.packageManager) != null) {
                runCatching {
                    context.startActivity(intent)
                    return true
                }
            }
        }

        runCatching {
            context.startActivity(
                openAppDetailsIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return true
        }
        return false
    }
}

