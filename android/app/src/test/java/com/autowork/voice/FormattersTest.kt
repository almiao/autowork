package com.autowork.voice

import com.autowork.voice.util.Formatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FormattersTest {

    @Test
    fun formatDuration_handlesMinutesAndHours() {
        assertEquals("00:00", Formatters.formatDuration(0))
        assertEquals("00:09", Formatters.formatDuration(9))
        assertEquals("10:00", Formatters.formatDuration(600))
        assertEquals("01:02:03", Formatters.formatDuration(3723))
    }

    @Test
    fun formatFileSize_formatsHumanReadableUnits() {
        assertEquals("0 B", Formatters.formatFileSize(0))
        assertEquals("512.0 KB", Formatters.formatFileSize(512 * 1024L))
        assertEquals("21.0 MB", Formatters.formatFileSize(21 * 1024L * 1024L))
    }

    @Test
    fun generateRecordingId_hasExpectedPrefix() {
        val id = Formatters.generateRecordingId(1_765_012_500_000L)
        assertTrue(id.startsWith("rec_"))
        assertTrue(id.length >= 26)
    }
}
