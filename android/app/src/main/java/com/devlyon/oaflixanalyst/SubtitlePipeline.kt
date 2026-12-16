package com.devlyon.oaflixanalyst

import java.io.File
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * A single caption with media-timeline timestamps (milliseconds).
 * Timestamps always refer to the original video, not the extracted audio file.
 */
data class SubtitleSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String
) {
    init {
        require(startMs >= 0) { "Subtitle start time cannot be negative." }
        require(endMs > startMs) { "Subtitle end time must be after its start time." }
        require(text.isNotBlank()) { "Subtitle text cannot be empty." }
    }
}

data class TranscriptionResult(
    val detectedLanguage: String?,
    val segments: List<SubtitleSegment>,
    val engineId: String,
    val modelId: String
) {
    init {
        require(segments.isNotEmpty()) { "No speech segments were produced." }
        require(engineId.isNotBlank()) { "A transcription engine identifier is required." }
        require(modelId.isNotBlank()) { "A model identifier is required." }
    }
}

/**
 * Contract for an offline recognizer. Implementations must run locally and must
 * never send audio, transcripts, or source URIs to a remote service.
 */
interface OfflineSpeechRecognizer {
    val engineId: String

    suspend fun transcribe(
        audioFile: File,
        modelDirectory: File,
        languageHint: String? = null,
        onProgress: (Float) -> Unit = {}
    ): TranscriptionResult
}

object SubtitleFormatter {
    fun toSrt(segments: List<SubtitleSegment>): String =
        format(segments, webVtt = false)

    fun toWebVtt(segments: List<SubtitleSegment>): String =
        format(segments, webVtt = true)

    fun writeSrt(segments: List<SubtitleSegment>, output: OutputStream) {
        output.writer(StandardCharsets.UTF_8).use { it.write(toSrt(segments)) }
    }

    fun writeWebVtt(segments: List<SubtitleSegment>, output: OutputStream) {
        output.writer(StandardCharsets.UTF_8).use { it.write(toWebVtt(segments)) }
    }

    private fun format(segments: List<SubtitleSegment>, webVtt: Boolean): String {
        require(segments.isNotEmpty()) { "There are no subtitle captions to export." }
        val ordered = segments.sortedWith(compareBy<SubtitleSegment> { it.startMs }.thenBy { it.endMs })
        val output = StringBuilder()
        if (webVtt) output.append("WEBVTT\n\n")

        ordered.forEachIndexed { index, segment ->
            require(segment.startMs >= 0 && segment.endMs > segment.startMs) {
                "Subtitle timestamps are invalid."
            }
            val start = timestamp(segment.startMs, webVtt)
            val end = timestamp(segment.endMs, webVtt)
            if (!webVtt) output.append(index + 1).append('\n')
            output.append(start).append(" --> ").append(end).append('\n')
            output.append(cleanCaption(segment.text)).append("\n\n")
        }
        return output.toString()
    }

    private fun timestamp(milliseconds: Long, webVtt: Boolean): String {
        val hours = milliseconds / 3_600_000
        val minutes = (milliseconds % 3_600_000) / 60_000
        val seconds = (milliseconds % 60_000) / 1_000
        val millis = milliseconds % 1_000
        val separator = if (webVtt) '.' else ','
        return "%02d:%02d:%02d%c%03d".format(hours, minutes, seconds, separator, millis)
    }

    private fun cleanCaption(value: String): String =
        value.replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
            .replace(Regex("[\\t ]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
}
