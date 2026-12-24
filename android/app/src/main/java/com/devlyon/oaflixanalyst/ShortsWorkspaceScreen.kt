package com.devlyon.oaflixanalyst

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val ShortsNight = Color(0xFF080D17)
private val ShortsPanel = Color(0xFF111D2E)
private val ShortsPanelRaised = Color(0xFF17263A)
private val ShortsBlue = Color(0xFF3698FF)
private val ShortsBlueSoft = Color(0xFF8CC8FF)
private val ShortsMuted = Color(0xFF9AAAC0)
private val ShortsLine = Color(0xFF293A50)
private val ShortsGreen = Color(0xFF55D6A0)

@Composable
fun ShortsWorkspaceScreen(
    selectedVideoName: String?,
    analysisRunning: Boolean,
    canGenerateMetadata: Boolean,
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

    val displayName = remember(selectedVideoName) {
        val raw = selectedVideoName?.substringAfterLast('/')?.substringAfterLast(':')?.trim().orEmpty()
        when {
            selectedVideoName.isNullOrBlank() -> "No video selected"
            raw.isBlank() -> "Selected short video"
            selectedVideoName.startsWith("video:") -> "Video $raw"
            else -> raw
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ShortsNight)
            .verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("OAFLIX", color = ShortsBlueSoft, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp)
            Box(Modifier.size(4.dp).background(ShortsLine, CircleShape))
            Text("SHORTS STUDIO", color = ShortsMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp)
        }

        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(
                "Make every second count.",
                color = Color.White,
                fontSize = 27.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                "Analyse a short clip, understand its story, then prepare metadata that is ready for review.",
                color = ShortsMuted,
                fontSize = 13.sp,
                lineHeight = 20.sp
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = ShortsPanel,
            shape = RoundedCornerShape(22.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("YOUR VIDEO", color = ShortsBlueSoft, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)
                    Spacer(Modifier.weight(1f))
                    if (selectedVideoName != null) {
                        Surface(color = Color(0xFF12372F), shape = CircleShape) {
                            Text("CLIP SELECTED", color = ShortsGreen, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp))
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        modifier = Modifier
                            .size(58.dp)
                            .background(ShortsPanelRaised, RoundedCornerShape(17.dp))
                            .border(1.dp, ShortsLine, RoundedCornerShape(17.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("▶", color = ShortsBlueSoft, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            displayName,
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (selectedVideoName == null) "Choose a vertical video to begin" else "Selected video · Ready for analysis",
                            color = ShortsMuted,
                            fontSize = 11.sp
                        )
                    }
                }

                OutlinedButton(
                    onClick = onChooseVideo,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    enabled = !analysisRunning,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ShortsBlueSoft)
                ) {
                    Text(if (selectedVideoName == null) "Choose a video" else "Replace selected video", fontWeight = FontWeight.SemiBold)
                }

                if (selectedVideoName != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Button(
                            onClick = onOpenAnalysis,
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            enabled = true,
                            shape = RoundedCornerShape(15.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ShortsBlue,
                                contentColor = Color.White,
                                disabledContainerColor = ShortsPanelRaised,
                                disabledContentColor = ShortsMuted
                            )
                        ) {
                            Text(
                                if (analysisRunning) "View live analysis" else "Analyse this clip",
                                fontWeight = FontWeight.Bold
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                if (!generatingMetadata) {
                                    generatingMetadata = true
                                    metadataError = null
                                    scope.launch {
                                        try {
                                            metadata = onGenerateMetadata()
                                        } catch (failure: Exception) {
                                            metadataError = failure.message ?: "Could not generate Shorts metadata."
                                        } finally {
                                            generatingMetadata = false
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            enabled = canGenerateMetadata && !analysisRunning && !generatingMetadata,
                            shape = RoundedCornerShape(15.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = ShortsBlueSoft,
                                disabledContentColor = ShortsMuted
                            )
                        ) {
                            Text(
                                if (generatingMetadata) "Creating title and description…" else "Generate title & description",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (!canGenerateMetadata && !analysisRunning) {
                            Text(
                                "Complete the video analysis first. The metadata generator uses the clip's transcript and visual findings.",
                                color = ShortsMuted,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            )
                        }
                        if (analysisRunning) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.size(7.dp).background(ShortsBlue, CircleShape))
                                Text("Analysis is running in the background.", color = ShortsBlueSoft, fontSize = 11.sp)
                            }
                        }
                    }
                } else {
                    Text(
                        "Your video stays on this device while Analyst processes its audio and visuals.",
                        color = ShortsMuted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }

                metadataError?.let {
                    Text(it, color = Color(0xFFFF958F), fontSize = 12.sp, lineHeight = 17.sp)
                }

                metadata?.let { draft ->
                    Surface(color = ShortsPanelRaised, shape = RoundedCornerShape(18.dp)) {
                        Column(
                            modifier = Modifier.padding(15.dp),
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Text("AI METADATA DRAFT", color = ShortsBlueSoft, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)
                            Text("TITLE", color = ShortsMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                            Text(draft.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 21.sp)
                            Text("DESCRIPTION", color = ShortsMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                            Text(draft.description, color = Color.White, fontSize = 13.sp, lineHeight = 19.sp)
                            val tags = (draft.hashtags + draft.keywords.map { if (it.startsWith("#")) it else "#" + it.replace(" ", "") }).distinct()
                            if (tags.isNotEmpty()) {
                                Text(tags.joinToString(" "), color = ShortsBlueSoft, fontSize = 12.sp, lineHeight = 18.sp)
                            }
                            Text("Confidence: ${draft.confidence}. Review before publishing.", color = ShortsMuted, fontSize = 10.sp)
                            draft.reviewNotes.forEach {
                                Text("• $it", color = ShortsMuted, fontSize = 11.sp, lineHeight = 16.sp)
                            }
                            OutlinedButton(
                                onClick = onOpenResults,
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                shape = RoundedCornerShape(13.dp)
                            ) {
                                Text("Open full analysis results", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                if (metadata == null) {
                    TextButtonLike(onClick = onOpenResults, enabled = selectedVideoName != null) {
                        Text("View analysis results", color = if (selectedVideoName != null) ShortsBlueSoft else ShortsMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = ShortsPanel,
            shape = RoundedCornerShape(22.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("SOCIAL LINK HELPER", color = ShortsBlueSoft, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)
                    Text("Have a clip link?", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("Check whether a link is from a supported platform.", color = ShortsMuted, fontSize = 12.sp)
                }

                OutlinedTextField(
                    value = socialUrl,
                    onValueChange = { socialUrl = it; linkMessage = null },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Paste a public video URL", color = ShortsMuted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ShortsBlue,
                        unfocusedBorderColor = ShortsLine,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedPlaceholderColor = ShortsMuted,
                        unfocusedPlaceholderColor = ShortsMuted
                    ),
                    shape = RoundedCornerShape(14.dp)
                )

                Button(
                    onClick = {
                        linkMessage = when {
                            socialUrl.isBlank() -> "Paste a video link first."
                            platform.isBlank() -> "This link is not from a supported platform."
                            else -> "$platform link recognised. Direct video downloading is not available for this link yet. Save the clip using the platform's own option, then upload the video above. Private or restricted videos may not be accessible."
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    enabled = socialUrl.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ShortsPanelRaised,
                        contentColor = ShortsBlueSoft,
                        disabledContainerColor = ShortsPanelRaised,
                        disabledContentColor = ShortsMuted
                    )
                ) {
                    Text("Check link", fontWeight = FontWeight.SemiBold)
                }

                linkMessage?.let {
                    Surface(color = ShortsPanelRaised, shape = RoundedCornerShape(13.dp)) {
                        Text(it, color = ShortsMuted, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(12.dp))
                    }
                }

                Text(
                    "Link checking does not download the video or bypass platform restrictions. Analyst analyses the actual file you select.",
                    color = ShortsMuted,
                    fontSize = 10.sp,
                    lineHeight = 15.sp
                )
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun TextButtonLike(
    onClick: () -> Unit,
    enabled: Boolean,
    content: @Composable () -> Unit
) {
    androidx.compose.foundation.clickable
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .then(if (enabled) Modifier else Modifier),
        contentAlignment = Alignment.CenterStart
    ) {
        if (enabled) {
            androidx.compose.material3.TextButton(onClick = onClick, content = content)
        } else {
            content()
        }
    }
}
