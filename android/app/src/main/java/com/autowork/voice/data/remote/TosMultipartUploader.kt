package com.autowork.voice.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Streams audio directly from local disk to Volcengine TOS pre-signed URLs
 * without routing audio bytes through the 1GB VPS and without loading large
 * multi-hour audio files into RAM.
 */
class TosMultipartUploader(
    private val httpClient: OkHttpClient = defaultUploadClient(),
) {
    suspend fun upload(
        file: File,
        mimeType: String,
        plan: UploadPlanDto,
        onProgress: suspend (Int) -> Unit,
    ): List<CompletedPartDto> = withContext(Dispatchers.IO) {
        require(file.exists() && file.length() > 0L) { "待上传音频文件不存在或为空" }
        val totalBytes = file.length()
        val mediaType = mimeType.toMediaType()

        if (plan.mode == "single") {
            val part = plan.parts.firstOrNull() ?: error("服务端未返回单文件预签名 URL")
            val etag = uploadSlice(
                file = file,
                offset = 0L,
                length = totalBytes,
                url = part.presignedUrl,
                mediaType = mediaType,
                onSliceBytesWritten = { written ->
                    val pct = ((written * 100L) / totalBytes).toInt().coerceIn(0, 99)
                    onProgress(pct)
                },
            )
            onProgress(100)
            return@withContext listOf(CompletedPartDto(partNumber = part.partNumber, etag = etag))
        }

        val sortedParts = plan.parts.sortedBy { it.partNumber }
        val partSize = plan.partSizeBytes.coerceAtLeast(1024L * 1024L)
        val completed = mutableListOf<CompletedPartDto>()
        var uploadedBeforeCurrentPart = 0L

        for (part in sortedParts) {
            val offset = (part.partNumber - 1).toLong() * partSize
            if (offset >= totalBytes) break
            val length = min(partSize, totalBytes - offset)

            val etag = uploadSlice(
                file = file,
                offset = offset,
                length = length,
                url = part.presignedUrl,
                mediaType = mediaType,
                onSliceBytesWritten = { sliceWritten ->
                    val overall = uploadedBeforeCurrentPart + sliceWritten
                    val pct = ((overall * 100L) / totalBytes).toInt().coerceIn(0, 99)
                    onProgress(pct)
                },
            )
            uploadedBeforeCurrentPart += length
            completed += CompletedPartDto(partNumber = part.partNumber, etag = etag)
            val pct = ((uploadedBeforeCurrentPart * 100L) / totalBytes).toInt().coerceIn(0, 99)
            onProgress(pct)
        }

        onProgress(100)
        completed
    }

    private fun uploadSlice(
        file: File,
        offset: Long,
        length: Long,
        url: String,
        mediaType: MediaType,
        onSliceBytesWritten: suspend (Long) -> Unit,
    ): String {
        val body = FileSliceRequestBody(
            file = file,
            offset = offset,
            length = length,
            contentType = mediaType,
            onBytesWritten = { written ->
                // Lightweight non-blocking progress hook via runBlocking only on chunk milestones
                kotlinx.coroutines.runBlocking {
                    onSliceBytesWritten(written)
                }
            },
        )

        val request = Request.Builder()
            .url(url)
            .put(body)
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string().orEmpty().take(200)
                throw IOException("TOS 上传失败 (HTTP ${response.code}): $errBody")
            }
            return response.header("ETag")
                ?: response.header("etag")
                ?: ""
        }
    }

    private class FileSliceRequestBody(
        private val file: File,
        private val offset: Long,
        private val length: Long,
        private val contentType: MediaType,
        private val onBytesWritten: (Long) -> Unit,
    ) : RequestBody() {

        override fun contentType(): MediaType = contentType

        override fun contentLength(): Long = length

        override fun writeTo(sink: BufferedSink) {
            val buffer = ByteArray(64 * 1024)
            var remaining = length
            var writtenTotal = 0L
            var lastReported = 0L

            RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                while (remaining > 0L) {
                    val toRead = min(buffer.size.toLong(), remaining).toInt()
                    val read = raf.read(buffer, 0, toRead)
                    if (read <= 0) break
                    sink.write(buffer, 0, read)
                    remaining -= read
                    writtenTotal += read
                    if (writtenTotal - lastReported >= 256 * 1024 || remaining == 0L) {
                        lastReported = writtenTotal
                        onBytesWritten(writtenTotal)
                    }
                }
            }
        }
    }

    companion object {
        fun defaultUploadClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
