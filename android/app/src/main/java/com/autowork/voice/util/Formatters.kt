package com.autowork.voice.util

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

object Formatters {
    private val displayTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.getDefault())
            .withZone(ZoneId.systemDefault())

    private val idTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
            .withZone(ZoneId.systemDefault())

    fun generateRecordingId(nowMillis: Long = System.currentTimeMillis()): String {
        val ts = idTimeFormatter.format(Instant.ofEpochMilli(nowMillis))
        val suffix = UUID.randomUUID().toString().replace("-", "").take(6)
        return "rec_${ts}_${suffix}"
    }

    fun toIsoUtc(epochMillis: Long): String = Instant.ofEpochMilli(epochMillis).toString()

    fun formatTimestamp(epochMillis: Long): String =
        displayTimeFormatter.format(Instant.ofEpochMilli(epochMillis))

    fun formatDuration(totalSeconds: Long): String {
        val safe = totalSeconds.coerceAtLeast(0L)
        val hours = safe / 3600
        val minutes = (safe % 3600) / 60
        val seconds = safe % 60
        return if (hours > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }
}
