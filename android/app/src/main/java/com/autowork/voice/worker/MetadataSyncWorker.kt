package com.autowork.voice.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.autowork.voice.AutoWorkApp
import com.autowork.voice.data.remote.UpdateMetadataRequest

/**
 * Pushes post-recording title / tags / note edits to the VPS API so the
 * corresponding GitHub Markdown YAML frontmatter is automatically updated.
 */
class MetadataSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as AutoWorkApp).container
        val settings = container.settingsStore.current()
        if (!settings.isServerConfigured) return Result.success()

        val repo = container.recordingRepository
        val dirtyItems = repo.getMetadataDirty()
        if (dirtyItems.isEmpty()) return Result.success()

        var anyFailed = false
        for (item in dirtyItems) {
            val remoteId = item.remoteRecordingId ?: continue
            try {
                val dto = container.apiClient.updateMetadata(
                    settings = settings,
                    recordingId = remoteId,
                    payload = UpdateMetadataRequest(
                        title = item.title,
                        tags = item.tagList(),
                        note = item.note,
                    ),
                )
                repo.applyRemoteStatus(item.id, dto)
                repo.clearMetadataDirty(item.id)
            } catch (e: Exception) {
                Log.w(TAG, "Failed syncing metadata for ${item.id}: ${e.message}")
                anyFailed = true
            }
        }
        return if (anyFailed && runAttemptCount < 3) Result.retry() else Result.success()
    }

    companion object {
        private const val TAG = "MetadataSyncWorker"
    }
}
