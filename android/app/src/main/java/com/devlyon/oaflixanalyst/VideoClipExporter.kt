package com.devlyon.oaflixanalyst

import android.content.Context
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.FileNotFoundException
import java.util.UUID
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.ProgressHolder
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Creates a real MP4 excerpt in app-private cache. The source URI is read-only and is
 * never overwritten. The caller copies the completed output to a user-selected SAF URI.
 */
@UnstableApi
class VideoClipExporter(context: Context) {
    private val appContext = context.applicationContext

    suspend fun export(
        source: Uri,
        startMs: Long,
        endMs: Long,
        cropVertical: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): File = withContext(Dispatchers.Main.immediate) {
        require(startMs >= 0L && endMs > startMs) { "Choose a valid clip range." }
        val outputDir = appContext.cacheDir.resolve("clip-exports").apply { mkdirs() }
        val output = outputDir.resolve("oaflix-clip-${UUID.randomUUID()}.mp4")
        val mediaItem = MediaItem.Builder()
            .setUri(source)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(endMs)
                    .build()
            )
            .build()
        val editedMediaItem = EditedMediaItem.Builder(mediaItem)
            .setEffects(
                Effects(
                    emptyList(),
                    // Render both exports instead of relying on compressed-sample trimming.
                    // 720p is widely supported by Android's hardware encoders and players.
                    if (cropVertical) listOf(
                        Presentation.createForWidthAndHeight(
                            720,
                            1280,
                            Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                        )
                    ) else listOf(Presentation.createForHeight(720))
                )
            )
            .build()
        suspendCancellableCoroutine { continuation ->
            val transformer = Transformer.Builder(appContext)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: androidx.media3.transformer.Composition, exportResult: ExportResult) {
                        if (continuation.isActive) {
                            onProgress(0.99f)
                            continuation.resume(output)
                        } else output.delete()
                    }

                    override fun onError(
                        composition: androidx.media3.transformer.Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        output.delete()
                        if (continuation.isActive) continuation.resumeWithException(
                            IOException("Clip export failed: ${exportException.message ?: "unsupported video format"}", exportException)
                        )
                    }
                })
                .build()

            var poller: kotlinx.coroutines.Job? = null
            continuation.invokeOnCancellation {
                poller?.cancel()
                runCatching { transformer.cancel() }
                output.delete()
            }
            try {
                transformer.start(editedMediaItem, output.absolutePath)
            } catch (failure: Exception) {
                output.delete()
                if (continuation.isActive) continuation.resumeWithException(failure)
            }

            // Transformer exposes progress snapshots; poll while the export is active.
            val progressHolder = ProgressHolder()
            poller = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate).launch {
                while (continuation.isActive) {
                    val state = runCatching { transformer.getProgress(progressHolder) }.getOrDefault(0)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress((progressHolder.progress / 100f).coerceIn(0f, 0.99f))
                    }
                    delay(350)
                }
            }
        }
    }

    // Inspect the actual MP4 container and a readable video sample, not just its filename.
    private fun verifyVideo(open: (MediaExtractor) -> Unit) {
        val extractor = MediaExtractor()
        try {
            open(extractor)
            val videoTrack = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) == MimeTypes.VIDEO_H264
            } ?: throw IOException("Export did not produce a compatible H.264 video track.")
            val format = extractor.getTrackFormat(videoTrack)
            if (!format.containsKey(MediaFormat.KEY_DURATION) || format.getLong(MediaFormat.KEY_DURATION) <= 0L)
                throw IOException("The exported video has no valid duration.")
            extractor.selectTrack(videoTrack)
            if (extractor.sampleTime < 0L) throw IOException("The exported video contains no readable frames.")
        } finally {
            extractor.release()
        }
    }

    suspend fun copyTo(file: File, destination: Uri) = withContext(Dispatchers.IO) {
        try {
            if (!file.isFile || file.length() <= 0L) throw IOException("The export is empty. Please export again.")
            verifyVideo { it.setDataSource(file.absolutePath) }
            val resolver = appContext.contentResolver
            // Explicitly truncate any previous content, and close the output before reopening it.
            val output = try {
                resolver.openOutputStream(destination, "rwt")
            } catch (_: FileNotFoundException) {
                resolver.openOutputStream(destination, "wt")
            } ?: throw IOException("The selected destination could not be opened.")
            val copied = output.use { stream ->
                file.inputStream().use { input -> input.copyTo(stream, 128 * 1024) }
            }
            if (copied != file.length()) throw IOException("The saved clip is incomplete. Please export again.")
            resolver.openAssetFileDescriptor(destination, "r")?.use { descriptor ->
                if (descriptor.length >= 0L && descriptor.length != copied)
                    throw IOException("The stored clip does not match the completed export.")
            }
            verifyVideo { it.setDataSource(appContext, destination, null) }
        } finally {
            file.delete()
        }
    }
}
