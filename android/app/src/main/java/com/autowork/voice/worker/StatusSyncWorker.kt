package com.autowork.voice.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.autowork.voice.AutoWorkApp
import com.autowork.voice.data.model.RecordingStatus

/**
 * Polls cloud processing status for recordings currently in UPLOADED / TRANSCRIBING / COMMITTING
 * so progress, GitHub links, and any server-side failure reasons stay visible in the App.
 */
class StatusSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as AutoWorkApp).container
        val settings = container.settingsStore.current()
        if (!settings.isServerConfigured) return Result.success()

        val repo = container.recordingRepository
        val activeItems = repo.getByStatuses(
            listOf(
                RecordingStatus.UPLOADED,
                RecordingStatus.TRANSCRIBING,
                RecordingStatus.COMMITTING,
            ),
        ).filter { !it.remoteRecordingId.isNullOrBlank() }

        if (activeItems.isEmpty()) return Result.success()

        return try {
            val remoteIds = activeItems.mapNotNull { it.remoteRecordingId }
            val remoteMap = container.apiClient.batchStatus(settings, remoteIds)
                .associateBy { it.recordingId }

            var stillPendingCount = 0
            for (local in activeItems) {
                val remoteId = local.remoteRecordingId ?: continue
                val dto = remoteMap[remoteId]
                if (dto != null) {
                    repo.applyRemoteStatus(local.id, dto)
                    if (RecordingStatus.fromRemote(dto.status).isCloudInProgress) {
                        stillPendingCount++
                    }
                } else {
                    stillPendingCount++
                }
            }

            if (stillPendingCount > 0) {
                container.workScheduler.enqueueStatusSync(delaySeconds = 30L)
            }
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "Status sync failed: ${e.message}")
            if (runAttemptCount < 3) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val TAG = "StatusSyncWorker"
    }
}
