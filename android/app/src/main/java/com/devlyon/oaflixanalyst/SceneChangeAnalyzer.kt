package com.devlyon.oaflixanalyst

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A visual transition candidate, not a claim about the semantic contents of a scene. */
data class SceneChange(
    val timestampMs: Long,
    val visualDifference: Float
)

data class SceneAnalysisResult(
    val sampledFrames: Int,
    val changes: List<SceneChange>,
    val samplingIntervalMs: Long
)

/**
 * Detects large visual histogram changes using low-resolution grayscale frames.
 * Frames are analysed in memory only and are never persisted to disk.
 * This is deliberately not described as violence/smoking/object recognition.
 */
class SceneChangeAnalyzer(
    private val context: Context,
    private val cancellation: AnalysisCancellation = AnalysisCancellation()
) {
    suspend fun analyse(
        source: Uri,
        durationMs: Long,
        onProgress: (Float) -> Unit = {}
    ): SceneAnalysisResult = withContext(Dispatchers.IO) {
        require(durationMs > 0L) { "The video duration is not available for scene analysis." }
        val intervalMs = max(MIN_INTERVAL_MS, (durationMs + MAX_SAMPLES - 1) / MAX_SAMPLES)
        val retriever = MediaMetadataRetriever()
        val changes = mutableListOf<SceneChange>()
        var previous: FloatArray? = null
        var sampled = 0
        try {
            retriever.setDataSource(context, source)
            var timestampMs = 0L
            while (timestampMs < durationMs && sampled < MAX_SAMPLES) {
                currentCoroutineContext().ensureActive()
                cancellation.check()
                val frame = retriever.getFrameAtTime(
                    timestampMs * 1_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST
                )
                currentCoroutineContext().ensureActive()
                cancellation.check()
                if (frame != null) {
                    try {
                        val histogram = grayscaleHistogram(frame)
                        val prior = previous
                        if (prior == null) {
                            changes += SceneChange(0L, 1f)
                        } else {
                            val difference = histogramDistance(prior, histogram)
                            if (difference >= CUT_THRESHOLD) {
                                changes += SceneChange(timestampMs, difference)
                            }
                        }
                        previous = histogram
                    } finally {
                        if (!frame.isRecycled) frame.recycle()
                    }
                }
                cancellation.check()
                sampled++
                onProgress((timestampMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f))
                timestampMs += intervalMs
            }
            onProgress(1f)
            SceneAnalysisResult(sampled, changes, intervalMs)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: RuntimeException) {
            throw IOException("The video frames could not be inspected on this device.", failure)
        } finally {
            retriever.release()
        }
    }

    private fun grayscaleHistogram(source: Bitmap): FloatArray {
        val width = min(HISTOGRAM_WIDTH, source.width.coerceAtLeast(1))
        val height = min(HISTOGRAM_HEIGHT, source.height.coerceAtLeast(1))
        val scaled = Bitmap.createScaledBitmap(source, width, height, true)
        try {
            val bins = FloatArray(HISTOGRAM_BINS)
            val pixels = IntArray(width * height)
            scaled.getPixels(pixels, 0, width, 0, 0, width, height)
            pixels.forEach { pixel ->
                val luminance = (0.2126f * ((pixel shr 16) and 0xff) +
                    0.7152f * ((pixel shr 8) and 0xff) +
                    0.0722f * (pixel and 0xff)).toInt().coerceIn(0, 255)
                bins[min(HISTOGRAM_BINS - 1, luminance * HISTOGRAM_BINS / 256)]++
            }
            val total = pixels.size.toFloat().coerceAtLeast(1f)
            for (index in bins.indices) bins[index] /= total
            return bins
        } finally {
            if (scaled !== source && !scaled.isRecycled) scaled.recycle()
        }
    }

    private fun histogramDistance(first: FloatArray, second: FloatArray): Float {
        var distance = 0f
        for (index in first.indices) distance += abs(first[index] - second[index])
        return distance / 2f
    }

    private companion object {
        const val MAX_SAMPLES = 360
        const val MIN_INTERVAL_MS = 2_000L
        const val HISTOGRAM_WIDTH = 48
        const val HISTOGRAM_HEIGHT = 27
        const val HISTOGRAM_BINS = 16
        const val CUT_THRESHOLD = 0.42f
    }
}

/** Speech-activity windows to review as possible Shorts; not semantic highlight detection. */
data class ShortsCandidate(
    val startMs: Long,
    val endMs: Long,
    val captionCount: Int,
    val speechCoverage: Float,
    val highlightScore: Int = 0,
    val reason: String = "Speech activity"
)

object ShortsCandidateSuggester {
    fun suggest(
        segments: List<SubtitleSegment>,
        minDurationMs: Long = 15_000L,
        maxDurationMs: Long = 60_000L,
        maxCandidates: Int = 12
    ): List<ShortsCandidate> {
        require(minDurationMs > 0L && maxDurationMs >= minDurationMs)
        if (segments.isEmpty()) return emptyList()
        val ordered = segments.sortedBy { it.startMs }
        val candidates = mutableListOf<ShortsCandidate>()
        var start = ordered.first().startMs
        var end = ordered.first().endMs
        var count = 1
        var coveredMs = (end - start).coerceAtLeast(0L)
        var candidateText = mutableListOf(ordered.first().text)

        fun addCandidate() {
            val duration = end - start
            if (duration in minDurationMs..maxDurationMs) {
                val text = candidateText.joinToString(" ").lowercase()
                val energeticTerms = listOf("wow", "amazing", "never", "secret", "love", "hate", "shocking", "finally", "why", "how", "best", "worst", "must", "truth", "surprise", "sorry", "yes", "no")
                val energy = energeticTerms.count { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(text) }
                val punctuation = candidateText.sumOf { line -> line.count { it == '!' || it == '?' } }
                val density = (count.toFloat() / (duration / 10_000f).coerceAtLeast(1f)).toInt()
                val score = (coveredMs.toFloat() / duration.toFloat() * 45f).toInt() + (energy * 5) + (punctuation * 3).coerceAtMost(15) + density.coerceAtMost(15)
                val reason = when {
                    energy >= 2 -> "Strong phrases detected"
                    punctuation >= 2 -> "Questions or emphatic dialogue"
                    density >= 5 -> "Dense dialogue segment"
                    else -> "Continuous speech segment"
                }
                candidates += ShortsCandidate(
                    start, end, count,
                    (coveredMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f),
                    score.coerceIn(0, 100), reason
                )
            }
        }

        for (segment in ordered.drop(1)) {
            val proposedEnd = max(end, segment.endMs)
            val gap = segment.startMs - end
            if (proposedEnd - start > maxDurationMs || gap > 5_000L) {
                addCandidate()
                start = segment.startMs
                end = segment.endMs
                count = 1
                coveredMs = (end - start).coerceAtLeast(0L)
                candidateText = mutableListOf(segment.text)
            } else {
                coveredMs += (segment.endMs - max(segment.startMs, end)).coerceAtLeast(0L)
                end = proposedEnd
                count++
                candidateText += segment.text
            }
        }
        addCandidate()
        return candidates
            .sortedWith(compareByDescending<ShortsCandidate> { it.highlightScore }.thenByDescending { it.speechCoverage }.thenByDescending { it.captionCount })
            .take(maxCandidates)
            .sortedBy { it.startMs }
    }
}
