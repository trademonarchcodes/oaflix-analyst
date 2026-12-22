package com.devlyon.oaflixanalyst

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val ShortsNight = Color(0xFF080E18)
private val ShortsPanel = Color(0xFF101B2B)
private val ShortsBlue = Color(0xFF65B5FF)
private val ShortsMuted = Color(0xFF9AAAC0)

@Composable
fun ShortsWorkspaceScreen(
    selectedVideoName: String?,
    analysisRunning: Boolean,
    onChooseVideo: () -> Unit,
    onOpenAnalysis: () -> Unit,
    onOpenResults: () -> Unit,
    onGenerateMetadata: suspend () -> ShortsAiDraft
) {
    var socialUrl by remember { mutableStateOf("") }
    var linkMessage by remember { mutableStateOf<String?>(null) }
    var generatingMetadata by remember { mutableStateOf(false) }
    var metadata by remember { mutableStateOf<ShortsAiDraft?>(null) }
    var metadataError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val host = remember(socialUrl) {
        runCatching {
            val value = socialUrl.trim().let { if (it.startsWith("http")) it else "https://$it" }
            java.net.URI(value).host?.lowercase().orEmpty()
        }.getOrDefault("")
    }
    val platform = when {
        host == "youtu.be" || host.endsWith("youtube.com") -> "YouTube"
        host.endsWith("tiktok.com") -> "TikTok"
        host.endsWith("instagram.com") -> "Instagram"
        host.endsWith("facebook.com") || host.endsWith("fb.watch") -> "Facebook"
        else -> ""
    }

    Column(
        Modifier.fillMaxSize().background(ShortsNight).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("SHORTS STUDIO", color = ShortsBlue, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
        Text("Analyse a short video", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.ExtraBold)
        Text("Upload a vertical clip to run the existing on-device audio and visual analysis, then review its transcript, story metadata and suggested moments.", color = ShortsMuted, fontSize = 13.sp, lineHeight = 19.sp)
        Column(Modifier.fillMaxWidth().background(ShortsPanel, RoundedCornerShape(16.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("UPLOAD A VIDEO", color = ShortsBlue, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            Text(selectedVideoName ?: "No short selected", color = Color.White, fontWeight = FontWeight.SemiBold)
            Button(onClick = onChooseVideo, modifier = Modifier.fillMaxWidth(), enabled = !analysisRunning) {
                Text(if (selectedVideoName == null) "CHOOSE SHORT VIDEO" else "CHOOSE ANOTHER VIDEO")
            }
            if (selectedVideoName != null) {
                OutlinedButton(
                    onClick = {
                        if (!generatingMetadata) {
                            generatingMetadata = true
                            metadataError = null
                            scope.launch {
                                try { metadata = onGenerateMetadata() }
                                catch (failure: Exception) { metadataError = failure.message ?: "Could not generate Shorts metadata." }
                                finally { generatingMetadata = false }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !analysisRunning && !generatingMetadata
                ) { Text(if (generatingMetadata) "GENERATING TITLE & DESCRIPTION…" else "GENERATE SHORTS TITLE & DESCRIPTION") }
                metadataError?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 12.sp) }
                metadata?.let { draft ->
                    Column(Modifier.fillMaxWidth().background(ShortsPanel, RoundedCornerShape(14.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("AI-GENERATED SHORTS METADATA", color = ShortsBlue, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Text("TITLE", color = ShortsMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(draft.title, color = Color.White, fontWeight = FontWeight.Bold)
                        Text("DESCRIPTION", color = ShortsMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(draft.description, color = Color.White, fontSize = 13.sp, lineHeight = 19.sp)
                        Text((draft.hashtags + draft.keywords.map { if (it.startsWith("#")) it else "#"+it.replace(" ", "") }).distinct().joinToString(" "), color = ShortsBlue, fontSize = 12.sp)
                        Text("Confidence: ${draft.confidence}. Review before publishing.", color = ShortsMuted, fontSize = 11.sp)
                        draft.reviewNotes.forEach { Text("• $it", color = ShortsMuted, fontSize = 11.sp) }
                    }
                }

                OutlinedButton(onClick = onOpenAnalysis, modifier = Modifier.fillMaxWidth(), enabled = !analysisRunning) {
                    Text(if (analysisRunning) "ANALYSIS RUNNING…" else "ANALYSE THIS VIDEO")
                }
                OutlinedButton(onClick = onOpenResults, modifier = Modifier.fillMaxWidth()) { Text("OPEN ANALYSIS RESULTS") }
            }
        }
        Column(Modifier.fillMaxWidth().background(ShortsPanel, RoundedCornerShape(16.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("SOCIAL VIDEO LINK", color = ShortsBlue, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            OutlinedTextField(
                value = socialUrl,
                onValueChange = { socialUrl = it; linkMessage = null },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Paste TikTok, Instagram, Facebook or YouTube URL") }
            )
            Button(
                onClick = {
                    linkMessage = when {
                        socialUrl.isBlank() -> "Paste a video link first."
                        platform.isBlank() -> "This link is not from a supported platform."
                        else -> "$platform link recognised. Direct video downloading is not available for this link yet. If the platform provides a save/download option, save the clip and upload the video above. Private or restricted videos may not be accessible."
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = socialUrl.isNotBlank()
            ) { Text("CHECK VIDEO LINK") }
            linkMessage?.let { Text(it, color = ShortsMuted, fontSize = 12.sp, lineHeight = 17.sp) }
            Text("Link checking does not bypass platform restrictions. Analyst analyses the actual video file you select; it does not pretend to analyse a link when the video itself is unavailable.", color = ShortsMuted, fontSize = 11.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.height(2.dp))
    }
}
