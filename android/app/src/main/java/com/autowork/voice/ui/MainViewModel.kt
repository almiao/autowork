package com.autowork.voice.ui

import android.app.Application
import android.media.MediaPlayer
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.autowork.voice.AutoWorkApp
import com.autowork.voice.data.local.AppSettings
import com.autowork.voice.data.model.RecordingEntity
import com.autowork.voice.data.model.RecordingStatus
import com.autowork.voice.recorder.RecordingLiveState
import com.autowork.voice.recorder.RecordingStateHolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

sealed class ConnectionTestState {
    data object Idle : ConnectionTestState()
    data object Testing : ConnectionTestState()
    data class Success(val message: String) : ConnectionTestState()
    data class Failure(val message: String) : ConnectionTestState()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as AutoWorkApp).container
    private val repository = container.recordingRepository
    private val settingsStore = container.settingsStore
    private val workScheduler = container.workScheduler

    val recordings: StateFlow<List<RecordingEntity>> = repository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val liveState: StateFlow<RecordingLiveState> = RecordingStateHolder.state

    val settings: StateFlow<AppSettings> = settingsStore.settings

    private val _playingRecordingId = MutableStateFlow<String?>(null)
    val playingRecordingId: StateFlow<String?> = _playingRecordingId.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _connectionTest = MutableStateFlow<ConnectionTestState>(ConnectionTestState.Idle)
    val connectionTest: StateFlow<ConnectionTestState> = _connectionTest.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun uploadOrRetry(recordingId: String) {
        viewModelScope.launch {
            val currentSettings = settingsStore.current()
            if (!currentSettings.isServerConfigured) {
                _snackbarMessage.value = "尚未配置服务端地址和 Token，请先前往设置页配置"
                return@launch
            }
            repository.markPendingUpload(recordingId)
            workScheduler.enqueueUpload(recordingId, forceManual = true)
            _snackbarMessage.value = "已加入上传队列"
        }
    }

    fun uploadAllPendingOrLocal() {
        viewModelScope.launch {
            val currentSettings = settingsStore.current()
            if (!currentSettings.isServerConfigured) {
                _snackbarMessage.value = "请先在设置页配置服务端地址与 API Token"
                return@launch
            }
            val targets = repository.getByStatuses(
                listOf(
                    RecordingStatus.LOCAL_ONLY,
                    RecordingStatus.PENDING_UPLOAD,
                    RecordingStatus.FAILED,
                ),
            )
            if (targets.isEmpty()) {
                _snackbarMessage.value = "没有待上传的录音"
                return@launch
            }
            for (item in targets) {
                repository.markPendingUpload(item.id)
                workScheduler.enqueueUpload(item.id, forceManual = true)
            }
            _snackbarMessage.value = "已开始补传 ${targets.size} 条录音"
        }
    }

    fun refreshCloudStatuses() {
        if (!settingsStore.current().isServerConfigured) {
            _snackbarMessage.value = "未配置服务端，仅显示本地状态"
            return
        }
        workScheduler.enqueueStatusSync(delaySeconds = 0L)
        workScheduler.enqueueMetadataSync()
        _snackbarMessage.value = "正在同步云端转写状态…"
    }

    fun saveMetadata(recordingId: String, title: String, tagsRaw: String, note: String) {
        viewModelScope.launch {
            val tags = tagsRaw
                .split(",", "，", " ")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            val updated = repository.updateLocalMetadata(recordingId, title, tags, note)
            if (updated != null && updated.remoteRecordingId != null && settingsStore.current().isServerConfigured) {
                workScheduler.enqueueMetadataSync()
                _snackbarMessage.value = "元信息已保存，正在同步更新 GitHub"
            } else {
                _snackbarMessage.value = "元信息已保存"
            }
        }
    }

    fun deleteRecording(recordingId: String) {
        if (_playingRecordingId.value == recordingId) {
            stopPlayback()
        }
        viewModelScope.launch {
            repository.deleteRecording(recordingId)
            _snackbarMessage.value = "已删除录音"
        }
    }

    fun importExternalAudio(uri: Uri) {
        viewModelScope.launch {
            val result = container.externalAudioImporter.importFromUri(uri)
            result.onSuccess { entity ->
                val hint = if (entity.statusEnum == RecordingStatus.PENDING_UPLOAD) {
                    "外部音频已导入并开始后台上传"
                } else {
                    "外部音频已导入本地列表"
                }
                _snackbarMessage.value = hint
            }.onFailure { err ->
                _snackbarMessage.value = "导入失败：${err.message ?: "无法读取文件"}"
            }
        }
    }

    fun toggleLocalPlayback(entity: RecordingEntity) {
        if (_playingRecordingId.value == entity.id) {
            stopPlayback()
            return
        }
        val path = entity.localFilePath
        if (path.isNullOrBlank() || !File(path).exists()) {
            _snackbarMessage.value = "本地音频已清理或不存在"
            return
        }
        stopPlayback()
        runCatching {
            val player = MediaPlayer().apply {
                setDataSource(path)
                prepare()
                setOnCompletionListener {
                    stopPlayback()
                }
                start()
            }
            mediaPlayer = player
            _playingRecordingId.value = entity.id
        }.onFailure {
            stopPlayback()
            _snackbarMessage.value = "无法播放该音频：${it.message}"
        }
    }

    fun stopPlayback() {
        mediaPlayer?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        mediaPlayer = null
        _playingRecordingId.value = null
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settingsStore.update(transform)
    }

    fun testServerConnection(baseUrl: String, token: String) {
        viewModelScope.launch {
            _connectionTest.value = ConnectionTestState.Testing
            runCatching {
                container.apiClient.healthCheck(baseUrl, token)
            }.onSuccess { resp ->
                val ver = if (resp.version.isNotBlank()) " (v${resp.version})" else ""
                _connectionTest.value = ConnectionTestState.Success("连接正常：${resp.status}$ver")
            }.onFailure { err ->
                _connectionTest.value = ConnectionTestState.Failure(
                    err.message ?: "无法连接到服务端",
                )
            }
        }
    }

    fun resetConnectionTest() {
        _connectionTest.value = ConnectionTestState.Idle
    }

    override fun onCleared() {
        stopPlayback()
        super.onCleared()
    }
}
