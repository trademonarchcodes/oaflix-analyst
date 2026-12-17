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

object OpenRouterStoryClient {
    private const val FUNCTION_URL =
        "https://ucmjkynbsuwvaqtfzrcq.supabase.co/functions/v1/oaflix-analyst-story-ai"
    private const val SUPABASE_PUBLISHABLE_KEY =
        "sb_publishable_M-YFR6WlHVbmPQiq6GY3Yg_-6ec8GOP"

    suspend fun generate(
        accessToken: String,
        transcript: TranscriptionResult,
        visualLabels: List<VisualLabel>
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
        val body = JSONObject()
            .put("transcript", transcriptText)
            .put("visual_labels", labels)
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
            val advisories = response.optJSONArray("content_advisories").toStringList()
            val shortDescription = response.optString("short_description").ifBlank {
                "No clear content advisory detected from the available analysis; manual review required."
            }
            val advisoryText = if (advisories.isEmpty()) shortDescription
                else advisories.joinToString(", ") + ". " + shortDescription
            AiStoryDraft(
                synopsis = response.optString("synopsis"),
                shortDescription = advisoryText.take(500),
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

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { index ->
            optString(index).trim().takeIf { it.isNotBlank() }
        }
    }
}
