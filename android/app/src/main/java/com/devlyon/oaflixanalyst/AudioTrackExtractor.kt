package com.devlyon.oaflixanalyst

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Extracts the original audio track into the current Analyst job workspace.
 *
 * This is a stream-copy/remux operation: it does not transcode, upload, alter,
 * move, or delete the source video. The resulting file is temporary and is
 * removed by AnalysisWorkspace when the job finishes or is recovered.
 */
object AudioTrackExtractor {
    @Throws(IOException::class)
    fun extract(
        context: Context,
        sourceUri: Uri,
        job: AnalysisWorkspace.WorkspaceJob
    ): File {
        val workspace = job.temporaryDirectory.canonicalFile
        if (!workspace.isDirectory ||
            workspace.parentFile != File(context.cacheDir, "oaflix-analyst-work").canonicalFile ||
            !File(workspace, ".oaflix-analyst-owned").isFile
        ) {
            throw SecurityException("Audio output must stay inside an active Analyst workspace.")
        }

        val output = File(workspace, "audio-track.m4a")
        if (output.exists()) throw IOException("An audio extraction already exists for this analysis.")

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            extractor.setDataSource(context, sourceUri, null)

            var audioTrack = -1
            var audioFormat: MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = index
                    audioFormat = format
                    break
                }
            }
            if (audioTrack < 0 || audioFormat == null) {
                throw IOException("No audio track was found in this video.")
            }

            val requestedBuffer = runCatching {
                if (audioFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                } else DEFAULT_BUFFER_BYTES
            }.getOrDefault(DEFAULT_BUFFER_BYTES)
            val bufferBytes = requestedBuffer.coerceIn(MIN_BUFFER_BYTES, MAX_BUFFER_BYTES)

            extractor.selectTrack(audioTrack)
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outputTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocateDirect(bufferBytes)
            val info = MediaCodec.BufferInfo()
            var samplesWritten = 0

            while (true) {
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                if (sampleSize > buffer.capacity()) {
                    throw IOException("An audio sample is larger than the safe processing buffer.")
                }

                info.set(
                    0,
                    sampleSize,
                    extractor.sampleTime,
                    extractor.sampleFlags
                )
                muxer.writeSampleData(outputTrack, buffer, info)
                samplesWritten++
                if (!extractor.advance()) break
            }

            if (samplesWritten == 0) throw IOException("The selected video contains no readable audio samples.")
            return output
        } catch (error: Exception) {
            output.delete()
            if (error is IOException) throw error
            throw IOException("Audio could not be extracted from this video. The original remains untouched.", error)
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private const val DEFAULT_BUFFER_BYTES = 1024 * 1024
    private const val MIN_BUFFER_BYTES = 256 * 1024
    private const val MAX_BUFFER_BYTES = 16 * 1024 * 1024
}
