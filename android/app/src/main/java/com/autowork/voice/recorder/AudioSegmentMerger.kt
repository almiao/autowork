package com.autowork.voice.recorder

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

data class MergeResult(
    val outputFile: File,
    val validSegmentCount: Int,
    val skippedSegmentCount: Int,
    val durationSec: Long,
)

/**
 * Losslessly concatenates multiple AAC/M4A recording segments into a single M4A file
 * using Android's built-in MediaExtractor + MediaMuxer without re-encoding.
 *
 * This preserves crash-safety during long recordings (every 10 minutes flushed to disk)
 * while still handing Volcengine Doubao ASR one continuous audio file so speaker
 * diarization IDs remain consistent across the entire meeting.
 */
object AudioSegmentMerger {
    private const val TAG = "AudioSegmentMerger"
    private const val BUFFER_SIZE = 256 * 1024 // 256 KB

    fun mergeSegments(segments: List<File>, outputFile: File): MergeResult {
        val candidates = segments
            .filter { it.exists() && it.length() > 1024L }
            .sortedBy { it.name }

        require(candidates.isNotEmpty()) { "没有可用的录音分段文件" }

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) {
            outputFile.delete()
        }

        // Fast path: only 1 valid segment -> direct copy
        if (candidates.size == 1) {
            candidates.first().copyTo(outputFile, overwrite = true)
            val durationSec = extractDurationSec(outputFile)
            return MergeResult(
                outputFile = outputFile,
                validSegmentCount = 1,
                skippedSegmentCount = segments.size - 1,
                durationSec = durationSec,
            )
        }

        val tempOut = File(outputFile.parentFile, "${outputFile.name}.tmp")
        if (tempOut.exists()) tempOut.delete()

        var muxer: MediaMuxer? = null
        var muxerTrackIndex = -1
        var muxerStarted = false
        var validCount = 0
        var skippedCount = segments.size - candidates.size
        var cumulativeOffsetUs = 0L
        val buffer = ByteBuffer.allocate(BUFFER_SIZE)
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            for (segment in candidates) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(segment.absolutePath)
                    val audioTrackIndex = findAudioTrackIndex(extractor)
                    if (audioTrackIndex < 0) {
                        Log.w(TAG, "Skipping segment with no audio track: ${segment.name}")
                        skippedCount++
                        continue
                    }

                    extractor.selectTrack(audioTrackIndex)
                    val format = extractor.getTrackFormat(audioTrackIndex)

                    if (!muxerStarted) {
                        muxer = MediaMuxer(
                            tempOut.absolutePath,
                            MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                        )
                        muxerTrackIndex = muxer.addTrack(format)
                        muxer.start()
                        muxerStarted = true
                    }

                    var segmentFirstPtsUs = -1L
                    var segmentLastPtsUs = 0L
                    var lastSampleDeltaUs = 21_333L // default ~1024 samples @ 48kHz / ~64ms @ 16kHz
                    var previousPtsUs = -1L

                    while (true) {
                        buffer.clear()
                        val sampleSize = extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break

                        val rawPtsUs = extractor.sampleTime
                        if (rawPtsUs < 0) {
                            extractor.advance()
                            continue
                        }
                        if (segmentFirstPtsUs < 0) {
                            segmentFirstPtsUs = rawPtsUs
                        }
                        val normalizedPtsUs = (rawPtsUs - segmentFirstPtsUs).coerceAtLeast(0L)
                        if (previousPtsUs >= 0 && normalizedPtsUs > previousPtsUs) {
                            lastSampleDeltaUs = normalizedPtsUs - previousPtsUs
                        }
                        previousPtsUs = normalizedPtsUs

                        val targetPtsUs = cumulativeOffsetUs + normalizedPtsUs
                        if (targetPtsUs >= segmentLastPtsUs) {
                            segmentLastPtsUs = targetPtsUs
                        }

                        bufferInfo.offset = 0
                        bufferInfo.size = sampleSize
                        bufferInfo.presentationTimeUs = targetPtsUs
                        bufferInfo.flags = mapExtractorFlagsToCodecFlags(extractor.sampleFlags)

                        muxer?.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
                        extractor.advance()
                    }

                    if (segmentFirstPtsUs >= 0) {
                        validCount++
                        val formatDurationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                            format.getLong(MediaFormat.KEY_DURATION)
                        } else {
                            0L
                        }
                        val computedEndUs = segmentLastPtsUs + lastSampleDeltaUs
                        val durationEndUs = cumulativeOffsetUs + formatDurationUs
                        cumulativeOffsetUs = maxOf(computedEndUs, durationEndUs)
                    } else {
                        skippedCount++
                    }
                } catch (e: Exception) {
                    // Corrupted tail segment after sudden crash/power loss: skip and keep intact ones
                    Log.w(TAG, "Skipping unreadable segment ${segment.name}: ${e.message}")
                    skippedCount++
                } finally {
                    runCatching { extractor.release() }
                }
            }

            check(muxerStarted && validCount > 0) { "所有录音分段均损坏，无法合并" }
            muxer?.stop()
            muxer?.release()
            muxer = null

            if (!tempOut.renameTo(outputFile)) {
                tempOut.copyTo(outputFile, overwrite = true)
                tempOut.delete()
            }

            val measuredDurationSec = extractDurationSec(outputFile)
            val fallbackDurationSec = (cumulativeOffsetUs / 1_000_000L).coerceAtLeast(1L)
            return MergeResult(
                outputFile = outputFile,
                validSegmentCount = validCount,
                skippedSegmentCount = skippedCount,
                durationSec = if (measuredDurationSec > 0) measuredDurationSec else fallbackDurationSec,
            )
        } catch (e: Exception) {
            runCatching { muxer?.release() }
            if (tempOut.exists()) tempOut.delete()
            throw e
        }
    }

    fun extractDurationSec(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            (durationMs / 1000L).coerceAtLeast(0L)
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return -1
    }

    private fun mapExtractorFlagsToCodecFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }
}
