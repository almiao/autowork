package com.autowork.voice.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.autowork.voice.ui.theme.SuccessGreen
import com.autowork.voice.ui.theme.WarningAmber
import com.autowork.voice.util.MagicOsKeepAliveHelper

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val batteryIgnored = MagicOsKeepAliveHelper.isIgnoringBatteryOptimizations(context)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("使用说明") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            GuideCard(title = "快捷开关录音方式") {
                GuideBullet("控制中心磁贴（最推荐）", "右上角下拉控制中心点一下「闪录」，锁屏状态下也可直接开录/停止，不打断当前界面。")
                GuideBullet("桌面小组件", "添加到主屏后，点击直接后台开录；录音时变红并显示时长，再点一次停止，不易忘关。")
                GuideBullet("点图标启动即录", "开启「启动即录音」后，点桌面「闪录」图标立即开录；从通知栏点进不会重复触发。")
                GuideBullet("通知栏控制", "息屏/亮屏通知栏直接点「暂停 / 继续 / 停止并保存」。")
                GuideBullet("外部音频导入", "在微信、系统录音机等分享任意音频文件，选择「闪录」即可导入队列。")

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            MagicOsKeepAliveHelper.requestAddQuickSettingsTile(context) { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("添加到控制中心")
                    }
                    OutlinedButton(
                        onClick = {
                            val ok = MagicOsKeepAliveHelper.requestPinHomeWidget(context)
                            val msg = if (ok) {
                                "已请求添加桌面小组件"
                            } else {
                                "请在桌面双指捏合 → 桌面卡片 → 底部「经典小组件」→ 拖出「闪录」"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("添加桌面小组件")
                    }
                }
            }

            GuideCard(title = "荣耀 MagicOS 息屏长录音保活") {
                Text(
                    text = "电池优化白名单状态：${if (batteryIgnored) "已开启" else "未开启（建议立即设置）"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (batteryIgnored) SuccessGreen else WarningAmber,
                    fontWeight = FontWeight.SemiBold,
                )
                GuideBullet("1. 忽略电池优化", "防止息屏录音和后台上传被系统休眠。")
                GuideBullet("2. 应用启动管理", "关闭「自动管理」，手动打开「允许自启动」「允许后台活动」。")
                GuideBullet("3. 最近任务加锁", "上滑进入多任务界面，下拉「闪录」卡片加锁防止一键清理误杀。")

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    MagicOsKeepAliveHelper.requestIgnoreBatteryOptimizationIntent(context),
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("电池优化白名单")
                    }
                    OutlinedButton(
                        onClick = {
                            MagicOsKeepAliveHelper.openMagicOsAutoStartSettings(context)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("应用启动管理")
                    }
                }
            }

            GuideCard(title = "防丢与云端处理机制") {
                GuideBullet("10 分钟分段防丢", "录音期间每 10 分钟（可在设置调整）自动封口存盘，断电或异常中断下次打开自动恢复；结束时本机无损合并为单文件，保证全程说话人 ID 一致。")
                GuideBullet("来电自动暂停", "录音期间接听电话自动暂停，挂断后自动续录同一场录音。")
                GuideBullet("无服务端离线可用", "默认开启自动上传；在未部署服务端时可先在设置页关闭自动上传（或先留空配置），录音会安全保存在本机，服务端就绪后可一键补传。")
                GuideBullet("自动清理", "仅在云端确认转写并写入 GitHub 成功后，按设置天数（默认 7 天）自动清理本机音频文件。")
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun GuideCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            content()
        }
    }
}

@Composable
private fun GuideBullet(label: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
