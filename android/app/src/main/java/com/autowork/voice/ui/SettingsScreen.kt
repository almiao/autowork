package com.autowork.voice.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.autowork.voice.data.local.AppSettings
import com.autowork.voice.ui.theme.RecordRed
import com.autowork.voice.ui.theme.SuccessGreen

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    connectionTest: ConnectionTestState,
    onBack: () -> Unit,
    onOpenGuide: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onTestConnection: (baseUrl: String, token: String) -> Unit,
) {
    var serverUrl by remember(settings.serverBaseUrl) { mutableStateOf(settings.serverBaseUrl) }
    var apiToken by remember(settings.apiToken) { mutableStateOf(settings.apiToken) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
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
            SectionTitle("录音")

            SettingSwitchRow(
                title = "启动即录音",
                checked = settings.autoRecordOnLaunch,
                onCheckedChange = { enabled ->
                    onUpdateSettings { it.copy(autoRecordOnLaunch = enabled) }
                },
            )

            SettingSwitchRow(
                title = "来电自动暂停并续录",
                checked = settings.pauseOnPhoneCall,
                onCheckedChange = { enabled ->
                    onUpdateSettings { it.copy(pauseOnPhoneCall = enabled) }
                },
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "自动分段时长",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5, 10, 15, 30).forEach { mins ->
                        FilterChip(
                            selected = settings.segmentDurationMinutes == mins,
                            onClick = {
                                onUpdateSettings { it.copy(segmentDurationMinutes = mins) }
                            },
                            label = { Text("${mins} 分钟") },
                        )
                    }
                }
            }

            HorizontalDivider()
            SectionTitle("云端上传")

            SettingSwitchRow(
                title = "自动上传",
                checked = settings.autoUploadEnabled,
                onCheckedChange = { enabled ->
                    onUpdateSettings { it.copy(autoUploadEnabled = enabled) }
                },
            )

            SettingSwitchRow(
                title = "仅 Wi-Fi 上传",
                checked = settings.wifiOnlyUpload,
                onCheckedChange = { enabled ->
                    onUpdateSettings { it.copy(wifiOnlyUpload = enabled) }
                },
            )

            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("服务端地址") },
                placeholder = { Text("https://www.envready.icu:8443") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = apiToken,
                onValueChange = { apiToken = it },
                label = { Text("API Token") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {
                        onUpdateSettings {
                            it.copy(
                                serverBaseUrl = serverUrl,
                                apiToken = apiToken,
                            )
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("保存")
                }

                OutlinedButton(
                    onClick = {
                        onUpdateSettings {
                            it.copy(
                                serverBaseUrl = serverUrl,
                                apiToken = apiToken,
                            )
                        }
                        onTestConnection(serverUrl, apiToken)
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        if (connectionTest is ConnectionTestState.Testing) "测试中…" else "测试连接",
                    )
                }
            }

            when (connectionTest) {
                is ConnectionTestState.Success -> {
                    Text(
                        text = connectionTest.message,
                        color = SuccessGreen,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                is ConnectionTestState.Failure -> {
                    Text(
                        text = connectionTest.message,
                        color = RecordRed,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                else -> Unit
            }

            HorizontalDivider()
            SectionTitle("本地清理")

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "转写完成后本地保留",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(3 to "3 天", 7 to "7 天", 30 to "30 天", 0 to "永久").forEach { (days, label) ->
                        FilterChip(
                            selected = settings.localRetentionDays == days,
                            onClick = {
                                onUpdateSettings { it.copy(localRetentionDays = days) }
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }

            HorizontalDivider()

            OutlinedButton(
                onClick = onOpenGuide,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("使用说明 · 快捷入口与荣耀保活设置")
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun SettingSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
