package com.autowork.voice

import com.autowork.voice.data.model.RecordingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStatusTest {

    @Test
    fun fromRemote_mapsKnownStates() {
        assertEquals(RecordingStatus.TRANSCRIBING, RecordingStatus.fromRemote("transcribing"))
        assertEquals(RecordingStatus.COMMITTING, RecordingStatus.fromRemote("COMMITTING"))
        assertEquals(RecordingStatus.COMPLETED, RecordingStatus.fromRemote("COMPLETED"))
        assertEquals(RecordingStatus.FAILED, RecordingStatus.fromRemote("FAILED"))
    }

    @Test
    fun helperFlags_areAccurate() {
        assertTrue(RecordingStatus.TRANSCRIBING.isCloudInProgress)
        assertTrue(RecordingStatus.COMMITTING.isCloudInProgress)
        assertFalse(RecordingStatus.COMPLETED.isCloudInProgress)

        assertTrue(RecordingStatus.LOCAL_ONLY.isRetryable)
        assertTrue(RecordingStatus.FAILED.isRetryable)
        assertFalse(RecordingStatus.COMPLETED.isRetryable)
    }
}
