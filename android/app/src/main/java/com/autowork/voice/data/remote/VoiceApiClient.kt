package com.autowork.voice.data.remote

import com.autowork.voice.data.local.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiException(
    val code: Int,
    override val message: String,
) : IOException(message)

class VoiceApiClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun healthCheck(baseUrl: String, token: String): HealthResponse =
        withContext(Dispatchers.IO) {
            val cleanBase = baseUrl.trim().trimEnd('/')
            require(cleanBase.startsWith("https://") || cleanBase.startsWith("http://")) {
                "服务端地址必须以 https:// 开头"
            }
            val reqBuilder = Request.Builder()
                .url("$cleanBase/api/v1/health")
                .get()
            if (token.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${token.trim()}")
            }
            executeAndDecode(reqBuilder.build())
        }

    suspend fun createRecording(
        settings: AppSettings,
        payload: CreateRecordingRequest,
    ): CreateRecordingResponse = withContext(Dispatchers.IO) {
        val req = authorizedRequest(settings, "/api/v1/recordings")
            .post(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeAndDecode(req)
    }

    suspend fun completeUpload(
        settings: AppSettings,
        recordingId: String,
        payload: CompleteUploadRequest,
    ): CompleteUploadResponse = withContext(Dispatchers.IO) {
        val req = authorizedRequest(settings, "/api/v1/recordings/$recordingId/complete-upload")
            .post(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeAndDecode(req)
    }

    suspend fun batchStatus(
        settings: AppSettings,
        recordingIds: List<String>,
    ): List<RecordingRemoteStatusDto> = withContext(Dispatchers.IO) {
        if (recordingIds.isEmpty()) return@withContext emptyList()
        val req = authorizedRequest(settings, "/api/v1/recordings/batch-status")
            .post(json.encodeToString(BatchStatusRequest(recordingIds)).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeAndDecode<BatchStatusResponse>(req).items
    }

    suspend fun retryRecording(
        settings: AppSettings,
        recordingId: String,
    ): RecordingRemoteStatusDto = withContext(Dispatchers.IO) {
        val req = authorizedRequest(settings, "/api/v1/recordings/$recordingId/retry")
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeAndDecode(req)
    }

    suspend fun updateMetadata(
        settings: AppSettings,
        recordingId: String,
        payload: UpdateMetadataRequest,
    ): RecordingRemoteStatusDto = withContext(Dispatchers.IO) {
        val req = authorizedRequest(settings, "/api/v1/recordings/$recordingId/metadata")
            .patch(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeAndDecode(req)
    }

    private fun authorizedRequest(settings: AppSettings, path: String): Request.Builder {
        require(settings.isServerConfigured) { "尚未配置服务端地址或 API Token" }
        val base = settings.serverBaseUrl.trim().trimEnd('/')
        return Request.Builder()
            .url("$base$path")
            .header("Authorization", "Bearer ${settings.apiToken.trim()}")
            .header("Accept", "application/json")
    }

    private inline fun <reified T> executeAndDecode(request: Request): T {
        httpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = bodyStr.take(240).ifBlank { response.message }
                throw ApiException(
                    code = response.code,
                    message = "服务端返回 HTTP ${response.code}: $detail",
                )
            }
            return json.decodeFromString(bodyStr)
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
