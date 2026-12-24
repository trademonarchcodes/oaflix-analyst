package com.devlyon.oaflixanalyst

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes the selected video's audio and streams it to a 16 kHz mono PCM16 WAV.
 * The WAV is written only inside the active Analyst-owned workspace. The source
 * Uri is read-only and is never copied over, moved, uploaded, or deleted.
 */
object AudioToWavConverter {
    private const val TARGET_RATE = 16_000
    private const val WAV_HEADER_SIZE = 44L
    private const val INPUT_TIMEOUT_US = 10_000L
    private const val OUTPUT_TIMEOUT_US = 10_000L

    @Throws(IOException::class)
    suspend fun convert(
        context: Context,
        sourceUri: Uri,
        job: AnalysisWorkspace.WorkspaceJob,
        onProgress: (Float) -> Unit = {},
        cancellation: AnalysisCancellation = AnalysisCancellation()
    ): File {
        val coroutine = currentCoroutineContext()
        coroutine.ensureActive()
        cancellation.check()
        val directory = job.temporaryDirectory.canonicalFile
        val expectedRoot = File(context.cacheDir, "oaflix-analyst-work").canonicalFile
        if (!directory.isDirectory || directory.parentFile != expectedRoot ||
            !File(directory, ".oaflix-analyst-owned").isFile
        ) throw SecurityException("Audio output must stay inside an active Analyst workspace.")

        val output = File(directory, "speech-16khz-mono.wav")
        if (output.exists()) throw IOException("A speech WAV already exists for this analysis.")

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var decoderStarted = false
        var writer: PcmWavWriter? = null
        try {
            extractor.setDataSource(context, sourceUri, null)
            var selectedTrack = -1
            var sourceFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                coroutine.ensureActive()
                cancellation.check()
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    selectedTrack = i
                    sourceFormat = format
                    break
                }
            }
            val format = sourceFormat ?: throw IOException("No audio track was found in this video.")
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("The audio format is not recognised.")
            val durationUs = runCatching {
                if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            }.getOrDefault(0L)

            extractor.selectTrack(selectedTrack)
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(format, null, null, 0)
            decoder.start()
            decoderStarted = true

            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var outputEnded = false
            var decodedFrames = 0L
            var inputFormat: MediaFormat? = null
            var resampler: StreamingMonoResampler? = null
            var lastProgress = 0f

            while (!outputEnded) {
                coroutine.ensureActive()
                cancellation.check()
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(INPUT_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)
                            ?: throw IOException("The audio decoder input buffer is unavailable.")
                        inputBuffer.clear()
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEnded = true
                        } else {
                            val sampleTime = extractor.sampleTime.coerceAtLeast(0L)
                            decoder.queueInputBuffer(inputIndex, 0, sampleSize, sampleTime, extractor.sampleFlags)
                            extractor.advance()
                        }
                    }
                }

                when (val outputIndex = decoder.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        inputFormat = decoder.outputFormat
                        val outputFormat = inputFormat
                        val rate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        val encoding = if (Build.VERSION.SDK_INT >= 24 &&
                            outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                        if (rate <= 0 || channels !in 1..8) throw IOException("The decoded audio format is unsupported.")
                        if (encoding != AudioFormat.ENCODING_PCM_16BIT &&
                            !(Build.VERSION.SDK_INT >= 24 && encoding == AudioFormat.ENCODING_PCM_FLOAT)
                        ) throw IOException("This device returned an unsupported decoded audio sample format.")
                        writer = PcmWavWriter(output)
                        resampler = StreamingMonoResampler(rate, channels, encoding, writer)
                    }
                    else -> if (outputIndex >= 0) {
                        val buffer = decoder.getOutputBuffer(outputIndex)
                        if (buffer != null && info.size > 0) {
                            val activeResampler = resampler
                                ?: throw IOException("The audio decoder did not provide its output format.")
                            val data = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                            data.position(info.offset)
                            data.limit(info.offset + info.size)
                            activeResampler.consume(data.slice().order(ByteOrder.LITTLE_ENDIAN))
                            decodedFrames += info.size
                        }
                        val isEnd = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        decoder.releaseOutputBuffer(outputIndex, false)
                        if (durationUs > 0L) {
                            val progress = (info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 0.99f)
                            if (progress > lastProgress) {
                                lastProgress = progress
                                onProgress(progress)
                            }
                        }
                        if (isEnd) outputEnded = true
                    }
                }
            }

            coroutine.ensureActive()
            cancellation.check()
            val completedWriter = writer ?: throw IOException("No decoded audio was produced.")
            resampler?.finish()
            completedWriter.finish()
            if (completedWriter.sampleCount == 0L) throw IOException("The video contains no decodable audio samples.")
            onProgress(1f)
            return output
        } catch (error: Exception) {
            runCatching { writer?.close() }
            output.delete()
            if (error is CancellationException || error is IOException) throw error
            throw IOException("Audio could not be converted for offline subtitles. The original video remains untouched.", error)
        } finally {
            if (decoderStarted) runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private class StreamingMonoResampler(
        private val inputRate: Int,
        private val channels: Int,
        private val encoding: Int,
        private val output: PcmWavWriter
    ) {
        private var inputFrameIndex = 0L
        private var nextOutputFrame = 0L
        private var previousSample = 0f
        private var hasPrevious = false

        fun consume(buffer: ByteBuffer) {
            val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
            val frameBytes = channels * bytesPerSample
            while (buffer.remaining() >= frameBytes) {
                var mono = 0f
                repeat(channels) {
                    mono += if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                        buffer.float.coerceIn(-1f, 1f)
                    } else {
                        (buffer.short.toFloat() / 32768f).coerceIn(-1f, 1f)
                    }
                }
                mono /= channels
                val currentIndex = inputFrameIndex
                if (!hasPrevious) {
                    previousSample = mono
                    hasPrevious = true
                    writeIfDue(mono, currentIndex)
                } else {
                    while (nextOutputFrame.toDouble() * inputRate / TARGET_RATE <= currentIndex.toDouble()) {
                        val position = nextOutputFrame.toDouble() * inputRate / TARGET_RATE
                        val fraction = (position - (currentIndex - 1).toDouble()).coerceIn(0.0, 1.0)
                        val interpolated = previousSample + (mono - previousSample) * fraction.toFloat()
                        output.writeSample(interpolated)
                        nextOutputFrame++
                    }
                    previousSample = mono
                }
                inputFrameIndex++
            }
        }

        private fun writeIfDue(sample: Float, index: Long) {
            val position = nextOutputFrame.toDouble() * inputRate / TARGET_RATE
            if (position <= index.toDouble()) {
                output.writeSample(sample)
                nextOutputFrame++
            }
        }

        fun finish() = Unit
    }

    private class PcmWavWriter(private val file: File) : AutoCloseable {
        private val output = RandomAccessFile(file, "rw")
        var sampleCount: Long = 0
            private set

        init {
            output.setLength(0)
            output.write(ByteArray(WAV_HEADER_SIZE.toInt()))
        }

        fun writeSample(value: Float) {
            if (sampleCount >= (0xffffffffL - WAV_HEADER_SIZE) / 2L) {
                throw IOException("The decoded audio is too large for a standard WAV file.")
            }
            val pcm = (value.coerceIn(-1f, 1f) * if (value < 0f) 32768f else 32767f).toInt()
            output.write(pcm and 0xff)
            output.write((pcm shr 8) and 0xff)
            sampleCount++
        }

        fun finish() {
            val dataBytes = sampleCount * 2L
            output.seek(0)
            output.writeAscii("RIFF")
            output.writeIntLE((36L + dataBytes).toInt())
            output.writeAscii("WAVE")
            output.writeAscii("fmt ")
            output.writeIntLE(16)
            output.writeShortLE(1)
            output.writeShortLE(1)
            output.writeIntLE(TARGET_RATE)
            output.writeIntLE(TARGET_RATE * 2)
            output.writeShortLE(2)
            output.writeShortLE(16)
            output.writeAscii("data")
            output.writeIntLE(dataBytes.toInt())
            output.fd.sync()
            output.close()
        }

        override fun close() = output.close()

        private fun RandomAccessFile.writeAscii(value: String) = write(value.toByteArray(Charsets.US_ASCII))
        private fun RandomAccessFile.writeShortLE(value: Int) {
            write(value and 0xff)
            write((value ushr 8) and 0xff)
        }
        private fun RandomAccessFile.writeIntLE(value: Int) {
            write(value and 0xff)
            write((value ushr 8) and 0xff)
            write((value ushr 16) and 0xff)
            write((value ushr 24) and 0xff)
        }
    }
}
