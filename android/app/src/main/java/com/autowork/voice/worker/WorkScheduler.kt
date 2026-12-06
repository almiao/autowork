package com.autowork.voice.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.autowork.voice.data.local.SettingsStore
import java.util.concurrent.TimeUnit

class WorkScheduler(
    private val context: Context,
    private val settingsStore: SettingsStore,
) {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    fun enqueueUpload(recordingId: String, forceManual: Boolean = false) {
        val settings = settingsStore.current()
        val networkType = if (!forceManual && settings.wifiOnlyUpload) {
            NetworkType.UNMETERED
        } else {
            NetworkType.CONNECTED
        }

        val input = Data.Builder()
            .putString(UploadRecordingWorker.KEY_RECORDING_ID, recordingId)
            .putBoolean(UploadRecordingWorker.KEY_FORCE_MANUAL, forceManual)
            .build()

        val request = OneTimeWorkRequestBuilder<UploadRecordingWorker>()
            .setInputData(input)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(networkType)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG_UPLOAD)
            .build()

        workManager.enqueueUniqueWork(
            "upload_$recordingId",
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun enqueueStatusSync(delaySeconds: Long = 0L) {
        val request = OneTimeWorkRequestBuilder<StatusSyncWorker>()
            .setInitialDelay(delaySeconds.coerceAtLeast(0L), TimeUnit.SECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .addTag(TAG_STATUS_SYNC)
            .build()

        workManager.enqueueUniqueWork(
            "status_sync",
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun enqueueMetadataSync() {
        val request = OneTimeWorkRequestBuilder<MetadataSyncWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 20, TimeUnit.SECONDS)
            .addTag(TAG_METADATA_SYNC)
            .build()

        workManager.enqueueUniqueWork(
            "metadata_sync",
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun scheduleDailyLocalCleanup() {
        val request = PeriodicWorkRequestBuilder<LocalCleanupWorker>(1, TimeUnit.DAYS)
            .addTag(TAG_CLEANUP)
            .build()

        workManager.enqueueUniquePeriodicWork(
            "daily_local_audio_cleanup",
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    companion object {
        const val TAG_UPLOAD = "autowork_upload"
        const val TAG_STATUS_SYNC = "autowork_status_sync"
        const val TAG_METADATA_SYNC = "autowork_metadata_sync"
        const val TAG_CLEANUP = "autowork_cleanup"
    }
}
