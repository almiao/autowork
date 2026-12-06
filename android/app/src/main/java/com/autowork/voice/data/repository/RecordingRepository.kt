package com.autowork.voice.data.repository

import android.content.Context
import com.autowork.voice.data.local.RecordingDao
import com.autowork.voice.data.local.SettingsStore
import com.autowork.voice.data.model.RecordingEntity
import com.autowork.voice.data.model.RecordingStatus
import com.autowork.voice.data.remote.RecordingRemoteStatusDto
import kotlinx.coroutines.flow.Flow
import java.io.File

class RecordingRepository(
    private val context: Context,
    private val dao: RecordingDao,
    private val settingsStore: SettingsStore,
) {
    private val recordingsRootDir: File
        get() = File(context.filesDir, "recordings").apply { mkdirs() }

    private val segmentsRootDir: File
        get() = File(context.filesDir, "segments").apply { mkdirs() }

    fun observeAll(): Flow<List<RecordingEntity>> = dao.observeAll()

    suspend fun getById(id: String): RecordingEntity? = dao.getById(id)

    suspend fun getByStatuses(statuses: List<RecordingStatus>): List<RecordingEntity> =
        dao.getByStatuses(statuses.map { it.name })

    suspend fun getMetadataDirty(): List<RecordingEntity> = dao.getMetadataDirty()

    suspend fun upsert(entity: RecordingEntity) = dao.upsert(entity)

    fun segmentDirFor(recordingId: String): File = File(segmentsRootDir, recordingId)

    fun finalAudioFileFor(recordingId: String, ext: String = "m4a"): File =
        File(recordingsRootDir, "$recordingId.$ext")

    suspend fun updateSegmentProgress(id: String, durationSec: Long, segmentCount: Int) {
        val current = dao.getById(id) ?: return
        dao.update(
            current.copy(
                durationSec = durationSec,
                segmentCount = segmentCount,
                updatedAtMillis = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun markMerging(id: String, durationSec: Long) {
        val current = dao.getById(id) ?: return
        dao.update(
            current.copy(
                durationSec = durationSec,
                status = RecordingStatus.MERGING.name,
                updatedAtMillis = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun finalizeRecordedAudio(
        id: String,
        audioFile: File,
        durationSec: Long,
        segmentCount: Int,
        recoveredNote: String? = null,
    ): RecordingEntity {
        val now = System.currentTimeMillis()
        val settings = settingsStore.current()
        val shouldAutoUpload = settings.autoUploadEnabled && settings.isServerConfigured

        val targetStatus = if (shouldAutoUpload) {
            RecordingStatus.PENDING_UPLOAD
        } else {
            RecordingStatus.LOCAL_ONLY
        }

        val infoNote = when {
            !recoveredNote.isNullOrBlank() -> recoveredNote
            else -> null
        }

        val existing = dao.getById(id)
        val updated = (existing ?: RecordingEntity(
            id = id,
            createdAtMillis = now,
            updatedAtMillis = now,
        )).copy(
            updatedAtMillis = now,
            durationSec = durationSec,
            fileSizeBytes = audioFile.length(),
            localFilePath = audioFile.absolutePath,
            segmentDirPath = null,
            segmentCount = segmentCount,
            status = targetStatus.name,
            uploadProgress = 0,
            errorStage = null,
            errorMessage = if (settings.autoUploadEnabled && !settings.isServerConfigured) {
                "已本地保存（尚未配置服务端地址/Token，配好后可一键补传）"
            } else {
                null
            },
            note = if (infoNote != null && existing?.note.isNullOrBlank()) infoNote else existing?.note.orEmpty(),
        )
        dao.upsert(updated)
        return updated
    }

    suspend fun createImportedAudio(
        id: String,
        createdAtMillis: Long,
        audioFile: File,
        mimeType: String,
        fileExt: String,
        durationSec: Long,
        title: String,
    ): RecordingEntity {
        val settings = settingsStore.current()
        val shouldAutoUpload = settings.autoUploadEnabled && settings.isServerConfigured
        val entity = RecordingEntity(
            id = id,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = createdAtMillis,
            durationSec = durationSec,
            fileSizeBytes = audioFile.length(),
            mimeType = mimeType,
            fileExt = fileExt,
            source = RecordingEntity.SOURCE_EXTERNAL_IMPORT,
            localFilePath = audioFile.absolutePath,
            segmentCount = 1,
            status = if (shouldAutoUpload) RecordingStatus.PENDING_UPLOAD.name else RecordingStatus.LOCAL_ONLY.name,
            title = title,
            errorMessage = if (settings.autoUploadEnabled && !settings.isServerConfigured) {
                "已本地导入（尚未配置服务端，配好后可一键上传）"
            } else {
                null
            },
        )
        dao.upsert(entity)
        return entity
    }

    suspend fun markPendingUpload(id: String) {
        dao.updateStatusAndError(
            id = id,
            status = RecordingStatus.PENDING_UPLOAD.name,
            errorStage = null,
            errorMessage = null,
            updatedAt = System.currentTimeMillis(),
        )
    }

    suspend fun updateUploadProgress(id: String, progress: Int) {
        dao.updateUploadProgress(
            id = id,
            status = RecordingStatus.UPLOADING.name,
            progress = progress.coerceIn(0, 100),
            updatedAt = System.currentTimeMillis(),
        )
    }

    suspend fun markUploadCompleted(
        id: String,
        remoteRecordingId: String,
        remoteStatus: RecordingStatus,
        storageUri: String?,
    ) {
        val current = dao.getById(id) ?: return
        val now = System.currentTimeMillis()
        dao.update(
            current.copy(
                remoteRecordingId = remoteRecordingId,
                status = remoteStatus.name,
                uploadProgress = 100,
                storageUri = storageUri ?: current.storageUri,
                errorStage = null,
                errorMessage = null,
                updatedAtMillis = now,
            ),
        )
    }

    suspend fun applyRemoteStatus(id: String, dto: RecordingRemoteStatusDto) {
        val current = dao.getById(id) ?: return
        val now = System.currentTimeMillis()
        val nextStatus = RecordingStatus.fromRemote(dto.status)
        val completedAt = if (nextStatus == RecordingStatus.COMPLETED) {
            current.completedAtMillis ?: now
        } else {
            current.completedAtMillis
        }

        dao.update(
            current.copy(
                remoteRecordingId = dto.recordingId,
                status = nextStatus.name,
                errorStage = dto.errorStage,
                errorMessage = dto.errorMessage,
                githubPath = dto.githubPath ?: current.githubPath,
                githubUrl = dto.githubUrl ?: current.githubUrl,
                storageUri = dto.storageUri ?: current.storageUri,
                speakersCount = dto.speakersCount ?: current.speakersCount,
                completedAtMillis = completedAt,
                updatedAtMillis = now,
            ),
        )
    }

    suspend fun markFailed(id: String, stage: String, message: String) {
        dao.updateStatusAndError(
            id = id,
            status = RecordingStatus.FAILED.name,
            errorStage = stage,
            errorMessage = message,
            updatedAt = System.currentTimeMillis(),
        )
    }

    suspend fun updateLocalMetadata(
        id: String,
        title: String,
        tags: List<String>,
        note: String,
    ): RecordingEntity? {
        val current = dao.getById(id) ?: return null
        val updated = current.copy(
            title = title.trim(),
            tagsCsv = tags.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(","),
            note = note.trim(),
            metadataDirty = current.remoteRecordingId != null,
            updatedAtMillis = System.currentTimeMillis(),
        )
        dao.update(updated)
        return updated
    }

    suspend fun clearMetadataDirty(id: String) {
        val current = dao.getById(id) ?: return
        dao.update(
            current.copy(
                metadataDirty = false,
                updatedAtMillis = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun deleteRecording(id: String) {
        val current = dao.getById(id)
        if (current != null) {
            current.localFilePath?.let { File(it).delete() }
            current.segmentDirPath?.let { File(it).deleteRecursively() }
        }
        dao.deleteById(id)
    }

    /**
     * Deletes local audio files for recordings that have been confirmed COMPLETED on the cloud
     * for longer than `localRetentionDays`. Keeps the Room metadata row intact.
     */
    suspend fun cleanupExpiredLocalAudio(): Int {
        val retentionDays = settingsStore.current().localRetentionDays
        if (retentionDays <= 0) return 0
        val cutoffMillis = System.currentTimeMillis() - retentionDays * 24L * 60L * 60L * 1000L
        val candidates = dao.getEligibleForCleanup(cutoffMillis)
        var cleaned = 0
        for (item in candidates) {
            val path = item.localFilePath
            if (path != null) {
                val file = File(path)
                if (!file.exists() || file.delete()) {
                    dao.update(
                        item.copy(
                            localFilePath = null,
                            localCleanedUp = true,
                            updatedAtMillis = System.currentTimeMillis(),
                        ),
                    )
                    cleaned++
                }
            }
        }
        return cleaned
    }
}
