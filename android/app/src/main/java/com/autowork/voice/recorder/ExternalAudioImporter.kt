package com.autowork.voice.recorder

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.autowork.voice.data.model.RecordingEntity
import com.autowork.voice.data.model.RecordingStatus
import com.autowork.voice.data.repository.RecordingRepository
import com.autowork.voice.util.Formatters
import com.autowork.voice.worker.WorkScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Imports external audio shared from WeChat, Honor Recorder, or file managers
 * into the same local/cloud transcription pipeline.
 */
class ExternalAudioImporter(
    private val context: Context,
    private val repository: RecordingRepository,
    private val workScheduler: WorkScheduler,
) {
    suspend fun importFromUri(uri: Uri): Result<RecordingEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val mimeType = resolver.getType(uri) ?: "audio/mp4"
            val displayName = queryDisplayName(uri)
            val ext = guessExtension(displayName, mimeType)

            val now = System.currentTimeMillis()
            val id = Formatters.generateRecordingId(now)
            val targetFile = repository.finalAudioFileFor(id, ext)
            targetFile.parentFile?.mkdirs()

            resolver.openInputStream(uri)?.use { input ->
                targetFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: error("无法读取分享的音频文件")

            require(targetFile.length() > 0L) { "导入的音频文件为空" }

            val durationSec = AudioSegmentMerger.extractDurationSec(targetFile)
            val suggestedTitle = displayName
                ?.substringBeforeLast('.')
                ?.trim()
                .orEmpty()

            val entity = repository.createImportedAudio(
                id = id,
                createdAtMillis = now,
                audioFile = targetFile,
                mimeType = mimeType,
                fileExt = ext,
                durationSec = durationSec,
                title = suggestedTitle,
            )

            if (entity.statusEnum == RecordingStatus.PENDING_UPLOAD) {
                workScheduler.enqueueUpload(entity.id)
            }
            entity
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private fun guessExtension(displayName: String?, mimeType: String): String {
        val fromName = displayName
            ?.substringAfterLast('.', "")
            ?.lowercase()
            ?.takeIf { it in setOf("m4a", "mp3", "wav", "ogg", "opus", "aac", "amr", "flac", "mp4") }
        if (fromName != null) return fromName

        return when (mimeType.lowercase()) {
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/ogg", "audio/opus" -> "ogg"
            "audio/flac" -> "flac"
            "audio/amr" -> "amr"
            else -> "m4a"
        }
    }
}
