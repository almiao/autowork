package com.autowork.voice.recorder

import android.util.Log
import com.autowork.voice.data.model.RecordingStatus
import com.autowork.voice.data.repository.RecordingRepository
import com.autowork.voice.worker.WorkScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Recovers interrupted recording sessions (e.g. after sudden phone reboot or OS force-kill)
 * by merging all intact 10-minute segments that were already flushed to disk.
 */
class OrphanSessionRecoverer(
    private val repository: RecordingRepository,
    private val workScheduler: WorkScheduler,
) {
    suspend fun recoverInterruptedSessions(): Int = withContext(Dispatchers.IO) {
        if (RecordingStateHolder.state.value.phase != LivePhase.IDLE) {
            return@withContext 0
        }

        val staleSessions = repository.getByStatuses(
            listOf(RecordingStatus.RECORDING, RecordingStatus.MERGING),
        )
        var recoveredCount = 0

        for (session in staleSessions) {
            val segDir = session.segmentDirPath?.let { File(it) }
            val segments = segDir?.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".m4a") && it.length() > 1024L }
                ?.sortedBy { it.name }
                ?: emptyList()

            if (segments.isEmpty()) {
                repository.markFailed(
                    id = session.id,
                    stage = "recover",
                    message = "上次录音异常中断且未生成有效分段文件",
                )
                continue
            }

            try {
                val outFile = repository.finalAudioFileFor(session.id)
                val result = AudioSegmentMerger.mergeSegments(segments, outFile)
                segDir?.deleteRecursively()

                val entity = repository.finalizeRecordedAudio(
                    id = session.id,
                    audioFile = result.outputFile,
                    durationSec = result.durationSec.coerceAtLeast(session.durationSec),
                    segmentCount = result.validSegmentCount,
                    recoveredNote = if (result.skippedSegmentCount > 0) {
                        "异常中断后自动恢复（保留 ${result.validSegmentCount} 段，跳过 ${result.skippedSegmentCount} 段损坏尾部）"
                    } else {
                        "异常中断后已自动恢复全部 ${result.validSegmentCount} 段"
                    },
                )
                if (entity.statusEnum == RecordingStatus.PENDING_UPLOAD) {
                    workScheduler.enqueueUpload(entity.id)
                }
                recoveredCount++
                Log.i(TAG, "Recovered interrupted session ${session.id}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed recovering session ${session.id}", e)
                repository.markFailed(
                    id = session.id,
                    stage = "recover",
                    message = "异常中断恢复失败：${e.message ?: "文件已损坏"}",
                )
            }
        }
        recoveredCount
    }

    companion object {
        private const val TAG = "OrphanRecoverer"
    }
}
