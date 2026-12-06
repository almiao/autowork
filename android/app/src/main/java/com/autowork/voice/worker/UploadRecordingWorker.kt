package com.autowork.voice.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.autowork.voice.AutoWorkApp
import com.autowork.voice.data.model.RecordingStatus
import com.autowork.voice.data.remote.ApiException
import com.autowork.voice.data.remote.CompleteUploadRequest
import com.autowork.voice.data.remote.CreateRecordingRequest
import com.autowork.voice.util.Formatters
import java.io.File

class UploadRecordingWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val recordingId = inputData.getString(KEY_RECORDING_ID) ?: return Result.failure()
        val forceManual = inputData.getBoolean(KEY_FORCE_MANUAL, false)

        val container = (applicationContext as AutoWorkApp).container
        val repo = container.recordingRepository
        val settings = container.settingsStore.current()
        val api = container.apiClient
        val uploader = container.tosUploader

        val entity = repo.getById(recordingId) ?: return Result.success()

        // If auto-upload was turned off and this wasn't explicitly triggered by the user, keep local
        if (!forceManual && !settings.autoUploadEnabled) {
            if (entity.statusEnum == RecordingStatus.PENDING_UPLOAD) {
                repo.upsert(
                    entity.copy(
                        status = RecordingStatus.LOCAL_ONLY.name,
                        updatedAtMillis = System.currentTimeMillis(),
                    ),
                )
            }
            return Result.success()
        }

        if (!settings.isServerConfigured) {
            repo.markFailed(
                id = recordingId,
                stage = "config",
                message = "未配置服务端地址或 API Token，请在设置页完成配置后重试",
            )
            return Result.failure()
        }

        // If audio is already on cloud and failed at ASR/GitHub/Webhook, ask server to retry
        if (entity.remoteRecordingId != null &&
            entity.statusEnum == RecordingStatus.FAILED &&
            entity.errorStage != "upload" &&
            entity.errorStage != "config"
        ) {
            return try {
                val dto = api.retryRecording(settings, entity.remoteRecordingId)
                repo.applyRemoteStatus(recordingId, dto)
                container.workScheduler.enqueueStatusSync(delaySeconds = 15L)
                Result.success()
            } catch (e: Exception) {
                handleException(recordingId, "retry", e)
            }
        }

        val audioPath = entity.localFilePath
        val audioFile = audioPath?.let { File(it) }
        if (audioFile == null || !audioFile.exists() || audioFile.length() <= 0L) {
            repo.markFailed(
                id = recordingId,
                stage = "upload",
                message = "本地音频文件不存在，无法上传",
            )
            return Result.failure()
        }

        return try {
            repo.updateUploadProgress(recordingId, 1)

            val createResp = api.createRecording(
                settings = settings,
                payload = CreateRecordingRequest(
                    clientId = entity.id,
                    recordedAt = Formatters.toIsoUtc(entity.createdAtMillis),
                    durationSec = entity.durationSec,
                    fileSizeBytes = audioFile.length(),
                    mimeType = entity.mimeType,
                    fileExt = entity.fileExt,
                    source = entity.source,
                    title = entity.title,
                    tags = entity.tagList(),
                    note = entity.note,
                    partSizeBytes = DEFAULT_PART_SIZE_BYTES,
                ),
            )

            var lastSavedPct = 1
            val completedParts = uploader.upload(
                file = audioFile,
                mimeType = entity.mimeType,
                plan = createResp.upload,
                onProgress = { pct ->
                    if (pct >= lastSavedPct + 2 || pct == 100) {
                        lastSavedPct = pct
                        repo.updateUploadProgress(recordingId, pct)
                    }
                },
            )

            val completeResp = api.completeUpload(
                settings = settings,
                recordingId = createResp.recordingId,
                payload = CompleteUploadRequest(
                    uploadId = createResp.upload.uploadId,
                    parts = completedParts,
                ),
            )

            repo.markUploadCompleted(
                id = recordingId,
                remoteRecordingId = completeResp.recordingId,
                remoteStatus = RecordingStatus.fromRemote(completeResp.status),
                storageUri = completeResp.storageUri,
            )

            container.workScheduler.enqueueStatusSync(delaySeconds = 15L)
            Result.success()
        } catch (e: Exception) {
            handleException(recordingId, "upload", e)
        }
    }

    private suspend fun handleException(
        recordingId: String,
        stage: String,
        e: Exception,
    ): Result {
        Log.e(TAG, "Upload failed for $recordingId at stage=$stage", e)
        val container = (applicationContext as AutoWorkApp).container
        val repo = container.recordingRepository

        // Non-retryable client/auth errors (401/403/400)
        val isAuthOrClientError = e is ApiException && e.code in 400..499 && e.code != 429
        if (!isAuthOrClientError && runAttemptCount < MAX_RETRY_ATTEMPTS) {
            repo.markFailed(
                id = recordingId,
                stage = stage,
                message = "上传中断，将自动重试（第 ${runAttemptCount + 1}/$MAX_RETRY_ATTEMPTS 次）：${e.message ?: "网络异常"}",
            )
            return Result.retry()
        }

        repo.markFailed(
            id = recordingId,
            stage = stage,
            message = e.message ?: "网络请求失败",
        )
        return Result.failure()
    }

    companion object {
        private const val TAG = "UploadRecordingWorker"
        const val KEY_RECORDING_ID = "recording_id"
        const val KEY_FORCE_MANUAL = "force_manual"
        private const val DEFAULT_PART_SIZE_BYTES = 5L * 1024L * 1024L // 5MB
        private const val MAX_RETRY_ATTEMPTS = 4
    }
}
