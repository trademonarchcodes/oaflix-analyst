package com.devlyon.oaflixanalyst

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AiStoryDraft(
    val synopsis: String,
    val shortDescription: String,
    val extendedDescription: String,
    val genres: List<String>,
    val keywords: List<String>,
    val contentAdvisories: List<String>,
    val confidence: String,
    val reviewNotes: List<String>
)

data class ShortsAiDraft(
    val title: String,
    val description: String,
    val hashtags: List<String>,
    val keywords: List<String>,
    val confidence: String,
    val reviewNotes: List<String>
)

object OpenRouterStoryClient {
    private const val FUNCTION_URL =
        "https://ucmjkynbsuwvaqtfzrcq.supabase.co/functions/v1/oaflix-analyst-story-ai"
    private const val SUPABASE_PUBLISHABLE_KEY =
        "sb_publishable_M-YFR6WlHVbmPQiq6GY3Yg_-6ec8GOP"

    suspend fun generate(
        accessToken: String,
        transcript: TranscriptionResult,
        visualLabels: List<VisualLabel>,
        sceneChanges: List<SceneChange> = emptyList(),
        sourceName: String = ""
    ): AiStoryDraft = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank()) { "Sign in to OAFLIX Analyst before generating AI metadata." }
        val transcriptText = transcript.segments.joinToString("\n") { segment ->
            "[${segment.startMs}ms] ${segment.text.trim()}"
        }.take(30000)
        val labels = JSONArray()
        visualLabels.take(24).forEach { label ->
            labels.put(JSONObject()
                .put("label", label.text.take(80))
                .put("confidence", label.confidence.toDouble())
                .put("timestamp_ms", label.timestampMs))
        }
        val scenes = JSONArray()
        sceneChanges.take(24).forEach { scene ->
            scenes.put(JSONObject()
                .put("timestamp_ms", scene.timestampMs)
                .put("visual_difference", scene.visualDifference.toDouble())
                .put("meaning", "visual transition only; semantic content is unknown"))
        }
        val body = JSONObject()
            .put("transcript", transcriptText)
            .put("visual_labels", labels)
            .put("scene_notes", scenes)
            .put("media_context", JSONObject()
                .put("source_name", sourceName.take(120))
                .put("context_rule", "filename is a label only, not proof of plot events"))
            .put("advisory_format", "single_words")
        val connection = (URL(FUNCTION_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 60000
            doOutput = true
            setRequestProperty("apikey", SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val response = runCatching { JSONObject(raw) }.getOrNull()
                ?: throw IOException("The AI service returned an unreadable response.")
            if (status !in 200..299) {
                val message = response.optString("error").ifBlank {
                    if (status == 401 || status == 403) "Your OAFLIX session is no longer valid. Sign in again."
                    else "AI metadata generation failed (HTTP $status)."
                }
                throw IOException(message)
            }
            val advisories = AdvisoryLabels.normalise(response.optJSONArray("content_advisories").toStringList())
                .ifEmpty { AdvisoryLabels.normalise(response.optString("short_description").split(",")) }
            val advisoryText = AdvisoryLabels.format(advisories)
            AiStoryDraft(
                synopsis = response.optString("synopsis"),
                shortDescription = advisoryText,
                extendedDescription = response.optString("extended_description"),
                genres = response.optJSONArray("genres").toStringList(),
                keywords = response.optJSONArray("keywords").toStringList(),
                contentAdvisories = advisories,
                confidence = response.optString("confidence", "low"),
                reviewNotes = response.optJSONArray("review_notes").toStringList()
            )
        } finally {
            connection.disconnect()
        }
    }

    /** Generates Shorts publishing metadata from the analysed clip evidence. */
    suspend fun generateShortsMetadata(accessToken: String, transcript: TranscriptionResult, visualLabels: List<VisualLabel>, sourceName: String = ""): ShortsAiDraft = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank()) { "Sign in to OAFLIX Analyst before generating Shorts metadata." }
        val transcriptText = transcript.segments.joinToString("\n") { segment -> "[${segment.startMs}ms] ${segment.text.trim()}" }.take(30000)
        val labels = JSONArray()
        visualLabels.take(24).forEach { label -> labels.put(JSONObject().put("label", label.text.take(80)).put("confidence", label.confidence.toDouble()).put("timestamp_ms", label.timestampMs)) }
        require(transcriptText.isNotBlank() || labels.length() > 0) { "There is not enough analysed evidence to generate Shorts metadata." }
        val payload = JSONObject().put("task", "shorts_metadata").put("transcript", transcriptText).put("visual_labels", labels).put("media_context", JSONObject().put("source_name", sourceName.take(120)))
        val connection = (URL(FUNCTION_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; connectTimeout = 20000; readTimeout = 60000; doOutput = true
            setRequestProperty("apikey", SUPABASE_PUBLISHABLE_KEY); setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "application/json"); setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val raw = (if (status in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val response = runCatching { JSONObject(raw) }.getOrNull() ?: throw IOException("The Shorts AI service returned an unreadable response.")
            if (status !in 200..299) throw IOException(response.optString("error").ifBlank { "Shorts metadata generation failed (HTTP $status)." })
            val title = response.optString("title").trim(); val description = response.optString("description").trim()
            if (title.isBlank() || description.isBlank()) throw IOException("The Shorts AI returned incomplete metadata. Please retry.")
            ShortsAiDraft(title, description, response.optJSONArray("hashtags").toStringList(), response.optJSONArray("keywords").toStringList(), response.optString("confidence", "low"), response.optJSONArray("review_notes").toStringList())
        } finally { connection.disconnect() }
    }
    /** Only early evidence is sent for trailer narration; creator must still check for spoilers. */
    suspend fun generateTrailerNarration(
        accessToken: String, transcript: TranscriptionResult, visualLabels: List<VisualLabel>,
        cutoffMs: Long, maxWords: Int
    ): String = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank()) { "Sign in first." }
        val opening = transcript.segments.filter { it.endMs <= cutoffMs }
            .joinToString("\n") { "[${it.startMs}ms] ${it.text.trim()}" }.take(25000)
        val labels = JSONArray()
        visualLabels.filter { it.timestampMs <= cutoffMs }.take(24).forEach {
            labels.put(JSONObject().put("label", it.text).put("timestamp_ms", it.timestampMs))
        }
        require(opening.isNotBlank() || labels.length() > 0) { "Not enough opening-scene evidence. Write a narration draft manually." }
        val payload = JSONObject().put("task", "trailer_narration").put("max_words", maxWords)
            .put("transcript", opening).put("visual_labels", labels)
        val connection = (URL(FUNCTION_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; connectTimeout = 20000; readTimeout = 60000; doOutput = true
            setRequestProperty("apikey", SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val raw = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            val response = JSONObject(raw)
            if (code !in 200..299) throw IOException(response.optString("error", "Trailer AI is temporarily unavailable."))
            response.optString("narration").trim().takeIf { it.isNotBlank() } ?: throw IOException("No narration returned. Please retry.")
        } finally { connection.disconnect() }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { index ->
            optString(index).trim().takeIf { it.isNotBlank() }
        }
    }
}
