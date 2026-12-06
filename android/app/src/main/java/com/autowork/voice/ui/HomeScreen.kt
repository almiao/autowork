package com.autowork.voice.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autowork.voice.data.local.AppSettings
import com.autowork.voice.data.model.RecordingEntity
import com.autowork.voice.data.model.RecordingStatus
import com.autowork.voice.recorder.LivePhase
import com.autowork.voice.recorder.RecordingLiveState
import com.autowork.voice.ui.theme.CloudBlue
import com.autowork.voice.ui.theme.RecordRed
import com.autowork.voice.ui.theme.SuccessGreen
import com.autowork.voice.ui.theme.WarningAmber
import com.autowork.voice.util.Formatters
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    recordings: List<RecordingEntity>,
    liveState: RecordingLiveState,
    settings: AppSettings,
    playingRecordingId: String?,
    snackbarMessage: String?,
    onSnackbarShown: () -> Unit,
    onStartRecording: () -> Unit,
    onPauseRecording: () -> Unit,
    onResumeRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onOpenGuide: () -> Unit,
    onOpenSettings: () -> Unit,
    onRefreshStatus: () -> Unit,
    onUploadOrRetry: (String) -> Unit,
    onUploadAllPending: () -> Unit,
    onTogglePlayback: (RecordingEntity) -> Unit,
    onSaveMetadata: (id: String, title: String, tagsRaw: String, note: String) -> Unit,
    onDeleteRecording: (String) -> Unit,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var editingEntity by remember { mutableStateOf<RecordingEntity?>(null) }

    LaunchedEffect(snackbarMessage) {
        if (!snackbarMessage.isNullOrBlank()) {
            snackbarHostState.showSnackbar(snackbarMessage)
            onSnackbarShown()
        }
    }

    val pendingLocalCount = remember(recordings) {
        recordings.count {
            it.statusEnum == RecordingStatus.LOCAL_ONLY ||
                it.statusEnum == RecordingStatus.FAILED ||
                it.statusEnum == RecordingStatus.PENDING_UPLOAD
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "闪录",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
                actions = {
                    if (recordings.any { it.statusEnum.isCloudInProgress }) {
                        IconButton(onClick = onRefreshStatus) {
                            Icon(Icons.Default.Refresh, contentDescription = "同步状态")
                        }
                    }
                    IconButton(onClick = onOpenGuide) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                            contentDescription = "使用说明",
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "设置")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "hero_recorder") {
                LiveRecorderCard(
                    liveState = liveState,
                    onStart = onStartRecording,
                    onPause = onPauseRecording,
                    onResume = onResumeRecording,
                    onStop = onStopRecording,
                )
            }

            if (pendingLocalCount > 0 && settings.isServerConfigured) {
                item(key = "batch_upload_bar") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = CloudBlue.copy(alpha = 0.10f),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "$pendingLocalCount 条待上传",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(onClick = onUploadAllPending) {
                                Text("一键补传", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            item(key = "list_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "录音记录 (${recordings.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (!settings.autoUploadEnabled) {
                        Text(
                            text = "离线模式",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (recordings.isEmpty()) {
                item(key = "empty_state") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "暂无录音",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(recordings, key = { it.id }) { item ->
                    RecordingItemCard(
                        entity = item,
                        isPlaying = playingRecordingId == item.id,
                        onTogglePlayback = { onTogglePlayback(item) },
                        onEditMetadata = { editingEntity = item },
                        onUploadOrRetry = { onUploadOrRetry(item.id) },
                        onOpenGitHub = { url ->
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                        },
                        onDelete = { onDeleteRecording(item.id) },
                    )
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    editingEntity?.let { target ->
        MetadataEditDialog(
            entity = target,
            onDismiss = { editingEntity = null },
            onConfirm = { title, tags, note ->
                onSaveMetadata(target.id, title, tags, note)
                editingEntity = null
            },
        )
    }
}

@Composable
private fun LiveRecorderCard(
    liveState: RecordingLiveState,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    val isActive = liveState.isActive
    val containerColor = when (liveState.phase) {
        LivePhase.RECORDING -> RecordRed.copy(alpha = 0.12f)
        LivePhase.PAUSED, LivePhase.PAUSED_BY_CALL -> WarningAmber.copy(alpha = 0.12f)
        else -> MaterialTheme.colorScheme.surface
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isActive) 0.dp else 2.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp, horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (liveState.phase) {
                LivePhase.IDLE -> {
                    Button(
                        onClick = onStart,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = RecordRed),
                        modifier = Modifier.size(84.dp),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = "开始录音",
                            modifier = Modifier.size(38.dp),
                            tint = Color.White,
                        )
                    }
                    Text(
                        text = "点击开始录音",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                LivePhase.RECORDING, LivePhase.PAUSED, LivePhase.PAUSED_BY_CALL -> {
                    val statusText = when (liveState.phase) {
                        LivePhase.RECORDING -> "● 录音中"
                        LivePhase.PAUSED -> "❚❚ 已暂停"
                        LivePhase.PAUSED_BY_CALL -> "☎ 通话暂停中"
                        else -> ""
                    }
                    Text(
                        text = "$statusText · 第 ${liveState.segmentIndex} 段",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (liveState.phase == LivePhase.RECORDING) RecordRed else WarningAmber,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = Formatters.formatDuration(liveState.elapsedSec),
                        fontSize = 44.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (liveState.phase == LivePhase.RECORDING) {
                            OutlinedButton(
                                onClick = onPause,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("暂停")
                            }
                        } else {
                            FilledTonalButton(
                                onClick = onResume,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("继续")
                            }
                        }

                        Button(
                            onClick = onStop,
                            colors = ButtonDefaults.buttonColors(containerColor = RecordRed),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("停止")
                        }
                    }
                }

                LivePhase.MERGING -> {
                    CircularProgressIndicator(color = RecordRed)
                    Text(
                        text = "正在保存音频…",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordingItemCard(
    entity: RecordingEntity,
    isPlaying: Boolean,
    onTogglePlayback: () -> Unit,
    onEditMetadata: () -> Unit,
    onUploadOrRetry: () -> Unit,
    onOpenGitHub: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val status = entity.statusEnum
    val statusColor = when (status) {
        RecordingStatus.COMPLETED -> SuccessGreen
        RecordingStatus.FAILED -> RecordRed
        RecordingStatus.UPLOADING, RecordingStatus.UPLOADED, RecordingStatus.TRANSCRIBING, RecordingStatus.COMMITTING -> CloudBlue
        RecordingStatus.RECORDING, RecordingStatus.MERGING -> RecordRed
        RecordingStatus.LOCAL_ONLY, RecordingStatus.PENDING_UPLOAD -> WarningAmber
    }

    val hasLocalAudio = !entity.localCleanedUp &&
        !entity.localFilePath.isNullOrBlank() &&
        File(entity.localFilePath).exists()

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = entity.title.ifBlank { Formatters.formatTimestamp(entity.createdAtMillis) },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(statusColor.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    val label = when {
                        status == RecordingStatus.UPLOADING -> "上传中 ${entity.uploadProgress}%"
                        status == RecordingStatus.COMPLETED && entity.speakersCount != null ->
                            "已完成 · ${entity.speakersCount}人"
                        else -> status.displayLabel()
                    }
                    Text(
                        text = label,
                        color = statusColor,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            val metaParts = buildList {
                add(Formatters.formatTimestamp(entity.createdAtMillis))
                if (entity.durationSec > 0L) add(Formatters.formatDuration(entity.durationSec))
                if (entity.fileSizeBytes > 0L) add(Formatters.formatFileSize(entity.fileSizeBytes))
                if (entity.segmentCount > 1) add("${entity.segmentCount}段")
                if (entity.source == RecordingEntity.SOURCE_EXTERNAL_IMPORT) add("导入")
                if (entity.localCleanedUp) add("已清理")
            }
            Text(
                text = metaParts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (status == RecordingStatus.UPLOADING) {
                LinearProgressIndicator(
                    progress = { (entity.uploadProgress / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = CloudBlue,
                )
            }

            if (status == RecordingStatus.FAILED && !entity.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = RecordRed.copy(alpha = 0.08f),
                ) {
                    Text(
                        text = buildString {
                            if (!entity.errorStage.isNullOrBlank()) append("[${entity.errorStage}] ")
                            append(entity.errorMessage)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = RecordRed,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            val tags = entity.tagList()
            if (tags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    tags.forEach { tag ->
                        AssistChip(
                            onClick = onEditMetadata,
                            label = { Text("#$tag", style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
            }
            if (entity.note.isNotBlank()) {
                Text(
                    text = entity.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (hasLocalAudio && status != RecordingStatus.RECORDING) {
                        IconButton(onClick = onTogglePlayback, modifier = Modifier.size(36.dp)) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) "停止试听" else "试听",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    IconButton(onClick = onEditMetadata, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "编辑",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (status != RecordingStatus.RECORDING && status != RecordingStatus.MERGING) {
                        IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "删除",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!entity.githubUrl.isNullOrBlank()) {
                        TextButton(onClick = { onOpenGitHub(entity.githubUrl) }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("GitHub")
                        }
                    }
                    if (status.isRetryable) {
                        FilledTonalButton(
                            onClick = onUploadOrRetry,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (status == RecordingStatus.FAILED) "重试" else "上传")
                        }
                    }
                }
            }
        }
    }
}
