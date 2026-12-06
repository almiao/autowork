package com.autowork.voice.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class HealthResponse(
    val status: String,
    val version: String = "",
)

@Serializable
data class CreateRecordingRequest(
    @SerialName("client_id") val clientId: String,
    @SerialName("recorded_at") val recordedAt: String,
    @SerialName("duration_sec") val durationSec: Long,
    @SerialName("file_size_bytes") val fileSizeBytes: Long,
    @SerialName("mime_type") val mimeType: String,
    @SerialName("file_ext") val fileExt: String,
    val source: String,
    val title: String = "",
    val tags: List<String> = emptyList(),
    val note: String = "",
    @SerialName("part_size_bytes") val partSizeBytes: Long = 5L * 1024L * 1024L,
)

@Serializable
data class PresignedPartDto(
    @SerialName("part_number") val partNumber: Int,
    @SerialName("presigned_url") val presignedUrl: String,
)

@Serializable
data class UploadPlanDto(
    val mode: String, // "multipart" | "single"
    @SerialName("upload_id") val uploadId: String? = null,
    @SerialName("storage_key") val storageKey: String,
    @SerialName("part_size_bytes") val partSizeBytes: Long,
    val parts: List<PresignedPartDto>,
)

@Serializable
data class CreateRecordingResponse(
    @SerialName("recording_id") val recordingId: String,
    val status: String,
    val upload: UploadPlanDto,
)

@Serializable
data class CompletedPartDto(
    @SerialName("part_number") val partNumber: Int,
    val etag: String,
)

@Serializable
data class CompleteUploadRequest(
    @SerialName("upload_id") val uploadId: String? = null,
    val parts: List<CompletedPartDto> = emptyList(),
)

@Serializable
data class CompleteUploadResponse(
    @SerialName("recording_id") val recordingId: String,
    val status: String,
    @SerialName("storage_uri") val storageUri: String? = null,
)

@Serializable
data class BatchStatusRequest(
    @SerialName("recording_ids") val recordingIds: List<String>,
)

@Serializable
data class RecordingRemoteStatusDto(
    @SerialName("recording_id") val recordingId: String,
    val status: String,
    @SerialName("error_stage") val errorStage: String? = null,
    @SerialName("error_message") val errorMessage: String? = null,
    @SerialName("github_path") val githubPath: String? = null,
    @SerialName("github_url") val githubUrl: String? = null,
    @SerialName("storage_uri") val storageUri: String? = null,
    @SerialName("speakers_count") val speakersCount: Int? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class BatchStatusResponse(
    val items: List<RecordingRemoteStatusDto> = emptyList(),
)

@Serializable
data class UpdateMetadataRequest(
    val title: String,
    val tags: List<String>,
    val note: String,
)
