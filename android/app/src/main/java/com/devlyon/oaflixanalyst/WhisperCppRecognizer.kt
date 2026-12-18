package com.devlyon.oaflixanalyst

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * JNI bridge built from the pinned upstream whisper.cpp source.
 * Models are separate downloads and never bundled into the APK.
 */
internal object WhisperNative {
    init {
        System.loadLibrary("oaflix_whisper")
    }

    external fun initContext(modelPath: String): Long
    external fun freeContext(context: Long)
    external fun createCancelFlag(): Long
    external fun requestCancel(flag: Long)
    external fun freeCancelFlag(flag: Long)
    external fun transcribe(context: Long, audio: FloatArray, language: String, threads: Int, cancelFlag: Long): Int
    external fun getSegmentCount(context: Long): Int
    external fun getSegmentText(context: Long, index: Int): String
    external fun getSegmentStartMs(context: Long, index: Int): Long
    external fun getSegmentEndMs(context: Long, index: Int): Long
}

/**
 * Multilingual offline speech recognizer. Audio input must be a 16 kHz,
 * mono, signed 16-bit PCM WAV produced inside the active job workspace.
 *
 * Audio is passed to native inference in 30-second chunks so a full-length
 * feature does not need to be loaded into one enormous FloatArray.
 */
class WhisperCppRecognizer(private val cancellation: AnalysisCancellation = AnalysisCancellation()) : OfflineSpeechRecognizer {
    override val engineId: String = "whisper.cpp"

    override suspend fun transcribe(
        audioFile: File,
        modelDirectory: File,
        languageHint: String?,
        onProgress: (Float) -> Unit
    ): TranscriptionResult = withContext(Dispatchers.IO) {
        val coroutine = currentCoroutineContext()
        cancellation.check()
        coroutine.ensureActive()
        require(audioFile.isFile && audioFile.length() > WAV_HEADER_BYTES) {
            "The temporary WAV audio file is missing or empty."
        }
        val modelFile = resolveModelFile(modelDirectory)
        val modelId = modelFile.nameWithoutExtension
        val context = WhisperNative.initContext(modelFile.absolutePath)
        check(context != 0L) { "The offline speech model could not be loaded." }

        var cancelFlag = 0L
        var abortAttached = false
        try {
            cancellation.check()
            coroutine.ensureActive()
            cancelFlag = WhisperNative.createCancelFlag()
            check(cancelFlag != 0L) { "Could not allocate the speech cancellation flag." }
            val flag = cancelFlag
            cancellation.attachNativeAbort { WhisperNative.requestCancel(flag) }
            abortAttached = true
            cancellation.check()
            val allSegments = mutableListOf<SubtitleSegment>()
            Pcm16MonoWavReader(audioFile).use { reader ->
                require(reader.sampleRate == SAMPLE_RATE) {
                    "Speech audio must be converted to 16 kHz before transcription."
                }
                require(reader.channels == 1) {
                    "Speech audio must be mono before transcription."
                }

                val totalSamples = reader.sampleCount
                require(totalSamples > 0L) { "The WAV file contains no audio samples." }
                var processedSamples = 0L
                val chunkSize = SAMPLE_RATE * CHUNK_SECONDS
                val threadCount = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

                while (true) {
                    cancellation.check()
                    coroutine.ensureActive()
                    val pcm = reader.readFloatSamples(chunkSize)
                    if (pcm.isEmpty()) break

                    val nativeResult = WhisperNative.transcribe(
                        context,
                        pcm,
                        languageHint?.takeIf { it.isNotBlank() } ?: "auto",
                        threadCount,
                        cancelFlag
                    )
                    cancellation.check()
                    coroutine.ensureActive()
                    check(nativeResult == 0) {
                        "Offline transcription failed. The source video has not been changed."
                    }

                    val count = WhisperNative.getSegmentCount(context)
                    for (index in 0 until count) {
                        cancellation.check()
                        coroutine.ensureActive()
                        val text = WhisperNative.getSegmentText(context, index).trim()
                        if (text.isBlank()) continue
                        val start = processedSamples / SAMPLE_RATE * 1000L +
                            WhisperNative.getSegmentStartMs(context, index)
                        val end = processedSamples / SAMPLE_RATE * 1000L +
                            WhisperNative.getSegmentEndMs(context, index)
                        if (end > start) {
                            allSegments += SubtitleSegment(start, end, text)
                        }
                    }

                    processedSamples += pcm.size
                    onProgress((processedSamples.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f))
                }
            }

            cancellation.check()
            coroutine.ensureActive()
            check(allSegments.isNotEmpty()) { "No speech was detected in this video." }
            TranscriptionResult(
                detectedLanguage = languageHint?.takeIf { it.isNotBlank() },
                segments = allSegments,
                engineId = engineId,
                modelId = modelId
            )
        } finally {
            if (abortAttached) cancellation.detachNativeAbort()
            try {
                WhisperNative.freeContext(context)
            } finally {
                if (cancelFlag != 0L) WhisperNative.freeCancelFlag(cancelFlag)
            }
        }
    }

    private fun resolveModelFile(location: File): File {
        if (location.isFile && location.extension.equals("bin", ignoreCase = true)) return location
        require(location.isDirectory) { "The selected offline model folder does not exist." }
        val candidates = location.listFiles()
            ?.filter { it.isFile && it.extension.equals("bin", ignoreCase = true) }
            .orEmpty()
        require(candidates.size == 1) {
            "Place exactly one Whisper .bin model file in the selected model folder."
        }
        return candidates.single()
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK_SECONDS = 30
        const val WAV_HEADER_BYTES = 44L
    }
}

/** Reader for the PCM WAV format emitted by the Analyst audio preparation stage. */
private class Pcm16MonoWavReader(file: File) : Closeable {
    private val input = RandomAccessFile(file, "r")
    private var dataEndOffset: Long = 0L
    val sampleRate: Int
    val channels: Int
    val sampleCount: Long

    init {
        require(readAscii(4) == "RIFF") { "Audio must be a RIFF WAV file." }
        input.readIntLE() // RIFF chunk size
        require(readAscii(4) == "WAVE") { "Audio must be a WAV file." }

        var foundFormat = false
        var foundData = false
        var dataBytes = 0L
        var rate = 0
        var channelCount = 0
        var bits = 0
        var format = 0

        while (input.filePointer + 8 <= input.length()) {
            val chunkName = readAscii(4)
            val chunkSize = input.readUnsignedIntLE()
            val chunkEnd = input.filePointer + chunkSize
            when (chunkName) {
                "fmt " -> {
                    require(chunkSize >= 16) { "The WAV format header is invalid." }
                    format = input.readUnsignedShortLE()
                    channelCount = input.readUnsignedShortLE()
                    rate = input.readIntLE()
                    input.readIntLE() // byte rate
                    input.readUnsignedShortLE() // block alignment
                    bits = input.readUnsignedShortLE()
                    foundFormat = true
                }
                "data" -> {
                    dataBytes = chunkSize
                    dataEndOffset = input.filePointer + dataBytes
                    foundData = true
                    break
                }
            }
            input.seek(chunkEnd + (chunkSize and 1L))
        }

        require(foundFormat && foundData) { "The WAV file is missing its format or audio data." }
        require(format == 1 && bits == 16) { "Only signed 16-bit PCM WAV is supported by this stage." }
        require(channelCount == 1) { "The WAV audio must be mono." }
        require(rate == SAMPLE_RATE) { "The WAV audio must use a 16 kHz sample rate." }

        sampleRate = rate
        channels = channelCount
        sampleCount = dataBytes / 2L
    }

    fun readFloatSamples(maxSamples: Int): FloatArray {
        if (input.filePointer >= dataEndOffset) return FloatArray(0)
        val remaining = (dataEndOffset - input.filePointer) / 2L
        val count = minOf(maxSamples.toLong(), remaining).toInt()
        if (count <= 0) return FloatArray(0)
        val samples = FloatArray(count)
        repeat(count) { index ->
            val low = input.read()
            val high = input.read()
            if (low < 0 || high < 0) return samples.copyOf(index)
            val value = ((high shl 8) or low).toShort()
            samples[index] = value.toFloat() / 32768f
        }
        return samples
    }

    private fun readAscii(length: Int): String {
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return String(bytes, Charsets.US_ASCII)
    }

    override fun close() = input.close()

    private fun RandomAccessFile.readUnsignedShortLE(): Int =
        readUnsignedByte() or (readUnsignedByte() shl 8)

    private fun RandomAccessFile.readIntLE(): Int =
        readUnsignedByte() or (readUnsignedByte() shl 8) or
            (readUnsignedByte() shl 16) or (readUnsignedByte() shl 24)

    private fun RandomAccessFile.readUnsignedIntLE(): Long =
        readIntLE().toLong() and 0xffffffffL

    private companion object {
        const val SAMPLE_RATE = 16_000
    }
}
