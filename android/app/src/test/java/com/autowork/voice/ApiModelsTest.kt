package com.autowork.voice

import com.autowork.voice.data.remote.BatchStatusResponse
import com.autowork.voice.data.remote.CreateRecordingRequest
import com.autowork.voice.data.remote.CreateRecordingResponse
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiModelsTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun createRecordingRequest_serializesSnakeCaseFields() {
        val req = CreateRecordingRequest(
            clientId = "rec_20261206_171500_abc123",
            recordedAt = "2026-12-06T09:15:00Z",
            durationSec = 3600,
            fileSizeBytes = 22_000_000,
            mimeType = "audio/mp4",
            fileExt = "m4a",
            source = "app_record",
            tags = listOf("会议", "Q4"),
        )
        val raw = json.encodeToString(req)
        assertTrue(raw.contains("\"client_id\":\"rec_20261206_171500_abc123\""))
        assertTrue(raw.contains("\"part_size_bytes\":5242880"))
    }

    @Test
    fun createRecordingResponse_deserializesMultipartPlan() {
        val raw = """
            {
              "recording_id": "rec_123",
              "status": "PENDING_UPLOAD",
              "upload": {
                "mode": "multipart",
                "upload_id": "up_999",
                "storage_key": "recordings/2026/12/rec_123.m4a",
                "part_size_bytes": 5242880,
                "parts": [
                  { "part_number": 1, "presigned_url": "https://tos.example.com/p1" },
                  { "part_number": 2, "presigned_url": "https://tos.example.com/p2" }
                ]
              }
            }
        """.trimIndent()
        val parsed = json.decodeFromString<CreateRecordingResponse>(raw)
        assertEquals("rec_123", parsed.recordingId)
        assertEquals("multipart", parsed.upload.mode)
        assertEquals(2, parsed.upload.parts.size)
        assertEquals(2, parsed.upload.parts[1].partNumber)
    }

    @Test
    fun batchStatusResponse_deserializesUnknownFieldsSafely() {
        val raw = """
            {
              "items": [
                {
                  "recording_id": "rec_123",
                  "status": "COMPLETED",
                  "github_path": "transcripts/2026/12/rec_123.md",
                  "github_url": "https://github.com/u/r/blob/main/transcripts/2026/12/rec_123.md",
                  "speakers_count": 3,
                  "extra_future_field": true
                }
              ]
            }
        """.trimIndent()
        val parsed = json.decodeFromString<BatchStatusResponse>(raw)
        assertEquals(1, parsed.items.size)
        assertEquals(3, parsed.items.first().speakersCount)
    }
}
