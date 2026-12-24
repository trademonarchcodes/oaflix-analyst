package com.devlyon.oaflixanalyst

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class VisualLabel(val text: String, val confidence: Float, val timestampMs: Long)

data class StorySuggestions(
    val synopsis: String,
    val shortDescription: String,
    val extendedDescription: String,
    val genres: List<String>,
    val keywords: List<String>,
    val visualCategories: List<String> = emptyList()
)

/** Samples frames in memory and applies ML Kit's on-device image labeller. */
class VisualContentAnalyzer(
    private val context: Context,
    private val cancellation: AnalysisCancellation = AnalysisCancellation()
) {
    suspend fun analyse(source: Uri, durationMs: Long, onProgress: (Float) -> Unit = {}): List<VisualLabel> =
        withContext(Dispatchers.IO) {
            require(durationMs > 0L) { "Video duration is required for visual recognition." }
            val retriever = MediaMetadataRetriever()
            val labeler = ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.45f).build())
            val best = linkedMapOf<String, VisualLabel>()
            try {
                retriever.setDataSource(context, source)
                cancellation.check()
                val sampleCount = minOf(MAX_FRAMES, maxOf(1, (durationMs / SAMPLE_INTERVAL_MS).toInt() + 1))
                for (index in 0 until sampleCount) {
                    currentCoroutineContext().ensureActive()
                    cancellation.check()
                    val timeMs = if (sampleCount == 1) 0L else (durationMs * index) / sampleCount
                    val frame = retriever.getFrameAtTime(timeMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    currentCoroutineContext().ensureActive()
                    cancellation.check()
                    if (frame != null) {
                        try {
                            val task = labeler.process(InputImage.fromBitmap(frame, 0))
                            val labels = try {
                                // ML Kit Tasks are not directly cancellable. Poll in short
                                // intervals so cancellation stops additional frame work.
                                while (!task.isComplete) {
                                    currentCoroutineContext().ensureActive()
                                    cancellation.check()
                                    try {
                                        Tasks.await(task, 100, TimeUnit.MILLISECONDS)
                                    } catch (_: TimeoutException) {
                                        // Re-check the cancellation signal.
                                    }
                                }
                                Tasks.await(task)
                            } catch (cancelled: CancellationException) {
                                // Keep the bitmap and labeler alive until ML Kit releases
                                // the frame; then propagate cancellation and clean up safely.
                                runCatching { Tasks.await(task) }
                                throw cancelled
                            }
                            currentCoroutineContext().ensureActive()
                            cancellation.check()
                            labels.forEach { label ->
                                val key = label.text.trim().lowercase()
                                if (key.isNotBlank()) {
                                    val candidate = VisualLabel(label.text, label.confidence, timeMs)
                                    if ((best[key]?.confidence ?: -1f) < candidate.confidence) best[key] = candidate
                                }
                            }
                        } finally { if (!frame.isRecycled) frame.recycle() }
                    }
                    cancellation.check()
                    onProgress((index + 1f) / sampleCount)
                }
                best.values.sortedByDescending { it.confidence }.take(MAX_LABELS)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                throw IOException("On-device visual recognition could not inspect this video. Try another video or device.", failure)
            } finally {
                runCatching { labeler.close() }
                retriever.release()
            }
        }

    private companion object {
        const val MAX_FRAMES = 24
        const val SAMPLE_INTERVAL_MS = 5_000L
        const val MAX_LABELS = 30
    }
}

/** Creates editable metadata drafts from the real transcript and visual labels. */
object StorySuggestionEngine {
    /**
     * Offline fallback only. Image labels are never written into viewer-facing
     * synopsis/description fields: they are weak visual clues, not story context.
     * A real synopsis requires a language model grounded in the transcript and scenes.
     */
    fun suggest(transcript: TranscriptionResult, labels: List<VisualLabel>): StorySuggestions {
        val speech = transcript.segments.map { it.text.trim() }.filter { it.isNotBlank() }
        val transcriptText = speech.joinToString(" ").lowercase()
        val labelNames = labels.sortedByDescending { it.confidence }
            .map { it.text.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }

        val advisoryRules = linkedMapOf(
            "Profanity" to listOf("fuck", "shit", "bitch", "asshole", "damn"),
            "Violence" to listOf("kill", "murder", "blood", "weapon", "shoot", "stab", "fight", "attack"),
            "Smoking" to listOf("smoking", "cigarette", "cigar", "tobacco", "vape", "vaping"),
            "Alcohol" to listOf("alcohol", "beer", "wine", "drunk", "whiskey", "vodka"),
            "Drugs" to listOf("cocaine", "heroin", "marijuana", "weed", "drug"),
            "Sexuality" to listOf("sex", "sexual", "nude", "nudity"),
            "Self-harm" to listOf("suicide", "self-harm", "cut myself")
        )
        val visualAdvisories = listOf(
            "Smoking" to listOf("cigarette", "cigar", "smoking", "tobacco", "vape"),
            "Violence" to listOf("weapon", "gun", "blood", "fight", "violence")
        )
        val advisories = buildList {
            advisoryRules.forEach { (advisory, terms) ->
                if (terms.any { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(transcriptText) }) add(advisory)
            }
            visualAdvisories.forEach { (advisory, terms) ->
                if (labelNames.any { label -> terms.any { term -> label.contains(term, ignoreCase = true) } } && advisory !in this) add(advisory)
            }
        }
        val shortDescription = AdvisoryLabels.format(advisories)

        val words = speech.flatMap { it.lowercase().split(Regex("[^\\p{L}\\p{N}']+")) }.filter { it.length > 3 }
        val joined = (words + labelNames.map { it.lowercase() }).joinToString(" ")
        val genres = mutableListOf<String>()
        if (listOf("love", "relationship", "wedding", "romance").any { it in joined }) genres += "Romance"
        if (listOf("fight", "battle", "war", "chase", "action").any { it in joined }) genres += "Action"
        if (listOf("laugh", "comedy", "funny", "joke").any { it in joined }) genres += "Comedy"
        if (listOf("family", "mother", "father", "child", "home").any { it in joined }) genres += "Drama"
        if (listOf("music", "song", "dance", "concert").any { it in joined }) genres += "Music"
        val keywords = words.groupingBy { it }.eachCount().entries
            .sortedByDescending { it.value }.take(12).map { it.key }.distinct()

        val categoryRules = linkedMapOf(
            "People" to listOf("person", "people", "face", "human", "crowd"),
            "Animals" to listOf("animal", "dog", "cat", "bird", "horse", "wildlife"),
            "Food" to listOf("food", "fruit", "vegetable", "meal", "cooking"),
            "Sports" to listOf("sport", "football", "soccer", "basketball", "athlete"),
            "Vehicles" to listOf("car", "vehicle", "truck", "motorcycle", "airplane"),
            "Nature" to listOf("nature", "tree", "plant", "flower", "forest", "mountain", "water"),
            "Places" to listOf("building", "city", "street", "house", "indoor", "outdoor"),
            "Music & Performance" to listOf("music", "musical", "instrument", "dance", "stage")
        )
        val categories = categoryRules.filterValues { terms ->
            labelNames.any { label -> terms.any { it.equals(label, true) || label.contains(it, true) } }
        }.keys.toList()

        val synopsis = "Synopsis not generated: the offline draft cannot reliably understand the video's story. Generate an AI synopsis from the transcript and scene context, then review it before publishing."
        val extended = buildString {
            append("AI-generated story summary is not available in this offline draft.")
            if (speech.isNotEmpty()) append("\n\nA transcript is available for story analysis; it should be summarized in context rather than copied as a synopsis.")
            append("\n\nAutomated content advisories are possible indicators, not a confirmed age rating. Review the full video.")
        }
        return StorySuggestions(synopsis, shortDescription, extended, genres, keywords, categories)
    }
}
