package com.devlyon.oaflixanalyst

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

private val EditorWhite = Color(0xFFF4F7FC)
private val EditorMuted = Color(0xFF91A0B5)
private val EditorPanel = Color(0xFF101827)
private val EditorBlue = Color(0xFF55B4FF)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VideoPreview(videoUri: Uri, title: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // Selecting a video must not create a player, allocate decoder buffers,
    // or prepare an entire movie. Playback is optional and explicitly requested.
    var requested by remember(videoUri) { mutableStateOf(false) }
    var player by remember(videoUri) { mutableStateOf<ExoPlayer?>(null) }
    var previewError by remember(videoUri) { mutableStateOf<String?>(null) }

    DisposableEffect(videoUri, requested, context) {
        var opened: ExoPlayer? = null
        if (requested) {
            try {
                val loadControl = DefaultLoadControl.Builder()
                    .setBufferDurationsMs(1500, 5000, 1000, 1500)
                    .setTargetBufferBytes(8 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build()
                val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
                val previewPlayer = ExoPlayer.Builder(context, renderers).setLoadControl(loadControl).build()
                opened = previewPlayer
                previewPlayer.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        previewError = "Video playback failed on this device (" + error.errorCodeName + "). Try another player or re-export the clip."
                        requested = false
                    }
                })
                previewPlayer.setMediaItem(MediaItem.fromUri(videoUri))
                previewPlayer.playWhenReady = true
                previewPlayer.prepare()
                player = previewPlayer
            } catch (_: Exception) {
                runCatching { opened?.release() }
                opened = null
                player = null
                previewError = "Could not open preview. You can still analyse the selected video."
                requested = false
            }
        }
        onDispose {
            runCatching { opened?.release() }
            if (player === opened) player = null
        }
    }

    // Release native playback resources when the file picker or another
    // app takes over, instead of retaining the decoder in the background.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                runCatching { player?.stop() }
                requested = false
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(EditorPanel)) {
        val activePlayer = player
        if (requested && activePlayer != null) {
            AndroidView(
                modifier = Modifier.fillMaxWidth().height(218.dp),
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        this.player = activePlayer
                        useController = true
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    }
                },
                update = { it.player = activePlayer },
                onRelease = { it.player = null }
            )
            OutlinedButton(onClick = { requested = false }, modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp)) {
                Text("CLOSE PREVIEW")
            }
        } else {
            Box(Modifier.fillMaxWidth().height(132.dp), contentAlignment = Alignment.Center) {
                OutlinedButton(onClick = { previewError = null; requested = true }, enabled = !requested) {
                    Text(if (requested) "OPENING PREVIEW…" else "PLAY VIDEO PREVIEW", color = EditorBlue)
                }
            }
        }
        previewError?.let { Text(it, color = Color(0xFFFF9B9B), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 13.dp)) }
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
