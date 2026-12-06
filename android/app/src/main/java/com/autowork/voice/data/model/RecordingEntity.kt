package com.autowork.voice.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "recordings")
data class RecordingEntity(
    @PrimaryKey
    val id: String,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val durationSec: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val mimeType: String = "audio/mp4",
    val fileExt: String = "m4a",
    val source: String = SOURCE_APP_RECORD,
    val localFilePath: String? = null,
    val segmentDirPath: String? = null,
    val segmentCount: Int = 0,
    val status: String = RecordingStatus.RECORDING.name,
    val uploadProgress: Int = 0, // 0..100
    val errorStage: String? = null,
    val errorMessage: String? = null,
    val title: String = "",
    val tagsCsv: String = "",
    val note: String = "",
    val metadataDirty: Boolean = false,
    val remoteRecordingId: String? = null,
    val storageUri: String? = null,
    val githubPath: String? = null,
    val githubUrl: String? = null,
    val speakersCount: Int? = null,
    val completedAtMillis: Long? = null,
    val localCleanedUp: Boolean = false,
) {
    val statusEnum: RecordingStatus
        get() = runCatching { RecordingStatus.valueOf(status) }.getOrDefault(RecordingStatus.FAILED)

    fun tagList(): List<String> =
        tagsCsv.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    companion object {
        const val SOURCE_APP_RECORD = "app_record"
        const val SOURCE_EXTERNAL_IMPORT = "external_import"
    }
}
