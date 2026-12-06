package com.autowork.voice.data.model

enum class RecordingStatus {
    RECORDING,
    MERGING,
    LOCAL_ONLY,
    PENDING_UPLOAD,
    UPLOADING,
    UPLOADED,
    TRANSCRIBING,
    COMMITTING,
    COMPLETED,
    FAILED;

    val isCloudInProgress: Boolean
        get() = this == UPLOADED || this == TRANSCRIBING || this == COMMITTING

    val isRetryable: Boolean
        get() = this == FAILED || this == LOCAL_ONLY || this == PENDING_UPLOAD

    fun displayLabel(): String = when (this) {
        RECORDING -> "录音中"
        MERGING -> "合并分段中"
        LOCAL_ONLY -> "仅本地保存"
        PENDING_UPLOAD -> "等待上传"
        UPLOADING -> "上传中"
        UPLOADED -> "已上传，排队转写"
        TRANSCRIBING -> "云端转写中"
        COMMITTING -> "写入 GitHub 中"
        COMPLETED -> "已完成"
        FAILED -> "失败"
    }

    companion object {
        fun fromRemote(raw: String): RecordingStatus = when (raw.uppercase()) {
            "PENDING_UPLOAD" -> PENDING_UPLOAD
            "UPLOADING" -> UPLOADING
            "UPLOADED" -> UPLOADED
            "TRANSCRIBING" -> TRANSCRIBING
            "COMMITTING" -> COMMITTING
            "COMPLETED" -> COMPLETED
            "FAILED" -> FAILED
            else -> TRANSCRIBING
        }
    }
}
