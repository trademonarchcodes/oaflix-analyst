package com.devlyon.oaflixanalyst

import android.content.Context
import android.net.Uri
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
        val output = File.createTempFile("oaflix-clip-", ".mp4", outputDir)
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
                    if (cropVertical) listOf(
                        Presentation.createForWidthAndHeight(
                            1080,
                            1920,
                            Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                        )
                    ) else emptyList()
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
                            onProgress(1f)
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

    suspend fun copyTo(file: File, destination: Uri) = withContext(Dispatchers.IO) {
        try {
            appContext.contentResolver.openOutputStream(destination, "w")?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("The selected destination could not be opened.")
        } finally {
            file.delete()
        }
    }
}
