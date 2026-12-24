package com.devlyon.oaflixanalyst

import android.content.Context
import android.net.Uri
import java.io.IOException

/** Imports user-supplied SRT or WebVTT captions without loading a speech model. */
object ImportedSubtitleReader {
    fun read(context: Context, uri: Uri, durationMs: Long): TranscriptionResult {
        val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IOException("Could not open the selected subtitle file.")
        require(raw.length <= MAX_CHARS) { "Subtitle file is too large to import." }
        val normalized = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val blocks = normalized.split(Regex("""\n\s*\n"""))
        val segments = blocks.mapNotNull { block ->
            val lines = block.lines().map(String::trim)
            val timingIndex = lines.indexOfFirst { it.contains("-->") }
            if (timingIndex < 0) return@mapNotNull null
            val timing = lines[timingIndex].split("-->")
            if (timing.size != 2) return@mapNotNull null
            val start = parseTimestamp(timing[0].trim().substringBefore(' '))
            val end = parseTimestamp(timing[1].trim().substringBefore(' '))
            val caption = lines.drop(timingIndex + 1)
                .filterNot { it.startsWith("NOTE") || it.startsWith("STYLE") || it.startsWith("REGION") }
                .joinToString(" ").replace(Regex("<[^>]+>"), "").replace("&nbsp;", " ").trim()
            if (start == null || end == null || end <= start || caption.isBlank()) null
            else SubtitleSegment(start, minOf(end, durationMs.takeIf { it > 0 } ?: end), caption)
                .takeIf { it.endMs > it.startMs }
        }.sortedBy { it.startMs }
        require(segments.isNotEmpty()) { "No valid SRT or WebVTT captions were found. Choose a .srt or .vtt file." }
        return TranscriptionResult(null, segments, "imported-subtitles", "user-supplied")
    }

    private fun parseTimestamp(value: String): Long? = runCatching {
        val parts = value.replace(',', '.').split(':')
        require(parts.size in 2..3)
        val secondsPart = parts.last().split('.')
        val seconds = secondsPart[0].toLong()
        val millis = secondsPart.getOrNull(1)?.padEnd(3, '0')?.take(3)?.toLong() ?: 0L
        val minutes = parts[parts.size - 2].toLong()
        val hours = if (parts.size == 3) parts[0].toLong() else 0L
        ((hours * 3600 + minutes * 60 + seconds) * 1000) + millis
    }.getOrNull()

    private const val MAX_CHARS = 5_000_000
}
