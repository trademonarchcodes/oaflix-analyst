package com.devlyon.oaflixanalyst

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

private val EditorWhite = Color(0xFFF4F7FC)
private val EditorMuted = Color(0xFF91A0B5)
private val EditorPanel = Color(0xFF101827)
private val EditorBlue = Color(0xFF55B4FF)

@Composable
fun VideoPreview(videoUri: Uri, title: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val player = remember(videoUri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(videoUri))
            prepare()
            playWhenReady = false
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(EditorPanel)) {
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(218.dp),
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    this.player = player
                    useController = true
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                }
            },
            update = { it.player = player }
        )
        Text(title, color = EditorWhite, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp))
    }
}

@Composable
fun SubtitleEditorRow(index: Int, segment: SubtitleSegment, onChange: (SubtitleSegment) -> Unit) {
    // Keep the text-field state stable while the parent receives live edits.
    // Keying remember() by the changing segment resets the cursor/focus on every keystroke.
    var caption by remember(index) { mutableStateOf(segment.text) }
    var start by remember(index) { mutableStateOf(segment.startMs.toString()) }
    var end by remember(index) { mutableStateOf(segment.endMs.toString()) }
    Column(
        Modifier.fillMaxWidth().background(EditorPanel, RoundedCornerShape(13.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text("CAPTION ${index + 1}", color = EditorBlue, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = start, onValueChange = {
                start = it.filter(Char::isDigit)
                val a = start.toLongOrNull(); val b = end.toLongOrNull()
                if (a != null && b != null && b > a && caption.isNotBlank()) onChange(SubtitleSegment(a, b, caption))
            }, modifier = Modifier.weight(1f), label = { Text("Start (ms)") }, singleLine = true)
            OutlinedTextField(value = end, onValueChange = {
                end = it.filter(Char::isDigit)
                val a = start.toLongOrNull(); val b = end.toLongOrNull()
                if (a != null && b != null && b > a && caption.isNotBlank()) onChange(SubtitleSegment(a, b, caption))
            }, modifier = Modifier.weight(1f), label = { Text("End (ms)") }, singleLine = true)
        }
        OutlinedTextField(value = caption, onValueChange = {
            caption = it
            val a = start.toLongOrNull(); val b = end.toLongOrNull()
            if (it.isNotBlank() && a != null && b != null && b > a) onChange(SubtitleSegment(a, b, it))
        }, modifier = Modifier.fillMaxWidth(), label = { Text("Subtitle text") }, minLines = 2)
        Text("Edit wording and timestamps. Empty captions and invalid time ranges are not exported.", color = EditorMuted, fontSize = 10.sp)
    }
}
