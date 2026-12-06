package com.autowork.voice.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.autowork.voice.AutoWorkApp

class LocalCleanupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as AutoWorkApp).container
        val cleaned = container.recordingRepository.cleanupExpiredLocalAudio()
        if (cleaned > 0) {
            Log.i(TAG, "Cleaned up $cleaned expired local audio file(s)")
        }
        return Result.success()
    }

    companion object {
        private const val TAG = "LocalCleanupWorker"
    }
}
