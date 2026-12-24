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
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.ProgressHolder
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class VideoOrientation(val width: Int, val height: Int, val label: String) {
    LANDSCAPE(1280, 720, "16:9 landscape"),
    PORTRAIT(720, 1280, "9:16 portrait")
}

enum class VideoFrameMode { FIT, CROP }

enum class VideoCompressionPreset(val label: String, val targetMegabytes: Int, val maxHeight: Int, val sourceBitrateFactor: Double) {
    LIGHT("Light", 43, 1080, 0.65),
    BALANCED("Balanced", 42, 720, 0.40),
    STRONG("Strong", 35, 480, 0.25)
}

internal object VideoCompressionSpec {
    fun targetVideoBitrate(originalBytes: Long, durationMs: Long, preset: VideoCompressionPreset): Int {
        require(originalBytes > 0L && durationMs > 0L) { "Could not determine the source video size or duration." }
        val sourceTotalBitrate = (originalBytes.toDouble() * 8_000.0 / durationMs).toLong()
        val targetTotalBitrate = (preset.targetMegabytes.toDouble() * 1024.0 * 1024.0 * 8_000.0 / durationMs).toLong()
        val qualityLimited = (sourceTotalBitrate * preset.sourceBitrateFactor).toLong()
        return minOf(qualityLimited, targetTotalBitrate - 128_000L).coerceIn(250_000L, 8_000_000L).toInt()
    }

    fun savedPercent(originalBytes: Long, compressedBytes: Long): Int =
        if (originalBytes <= 0L) 0 else (((originalBytes - compressedBytes).toDouble() / originalBytes) * 100.0).toInt().coerceAtLeast(0)
}

internal object LandscapeExportSpec {
    const val WIDTH = 1280
    const val HEIGHT = 720

    fun hasExpectedSize(width: Int, height: Int, rotation: Int): Boolean {
        val sideways = ((rotation % 360) + 360) % 360 in setOf(90, 270)
        return (if (sideways) height else width) == WIDTH &&
            (if (sideways) width else height) == HEIGHT
    }

    fun retainsMedia(sourceDurationUs: Long, sourceHasAudio: Boolean, outputDurationUs: Long, outputHasAudio: Boolean): Boolean =
        outputDurationUs > 0L && (!sourceHasAudio || outputHasAudio) &&
            (sourceDurationUs <= 0L || kotlin.math.abs(outputDurationUs - sourceDurationUs) <= 1_000_000L)
}

/**
 * Creates a real MP4 excerpt or full-length landscape conversion in app-private cache. The source URI is read-only and is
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
    ): File {
        require(startMs >= 0L && endMs > startMs) { "Choose a valid clip range." }
        return render(source, startMs, endMs, cropVertical, false, onProgress)
    }

    /** Re-encodes the complete source locally at a requested H.264 bitrate; never modifies the original. */
    suspend fun exportCompressed(
        source: Uri,
        originalBytes: Long,
        durationMs: Long,
        preset: VideoCompressionPreset,
        onProgress: (Float) -> Unit = {}
    ): File {
        require(originalBytes > 0L && durationMs > 0L) { "Could not read the original file size and duration." }
        val sourceInfo = withContext(Dispatchers.IO) { inspectTracks { it.setDataSource(appContext, source, null) } }
        val bitrate = VideoCompressionSpec.targetVideoBitrate(originalBytes, durationMs, preset)
        var output: File? = null
        try {
            val rendered = render(source, null, null, false, false, onProgress, bitrate, preset.maxHeight)
            output = rendered
            val info = withContext(Dispatchers.IO) { verifyVideo { it.setDataSource(rendered.absolutePath) } }
            if (sourceInfo.hasAudio && !info.hasAudio)
                throw IOException("Compression finished without the original audio track. The original is unchanged.")
            if (!LandscapeExportSpec.retainsMedia(sourceInfo.durationUs, sourceInfo.hasAudio, info.durationUs, info.hasAudio))
                throw IOException("Compressed video duration does not match the original.")
            if (rendered.length() >= originalBytes)
                throw IOException("This source is already highly compressed. The new copy was not smaller, so it was discarded.")
            return rendered
        } catch (failure: Throwable) {
            output?.delete()
            throw failure
        }
    }

    /** Converts a complete video to portrait or landscape locally. FIT preserves every edge with padding; CROP fills the frame. */
    suspend fun exportConverted(
        source: Uri,
        orientation: VideoOrientation,
        frameMode: VideoFrameMode = VideoFrameMode.FIT,
        onProgress: (Float) -> Unit = {}
    ): File {
        val sourceInfo = withContext(Dispatchers.IO) { inspectTracks { it.setDataSource(appContext, source, null) } }
        var output: File? = null
        try {
            val rendered = render(source, null, null, false, false, onProgress,
                orientation = orientation, frameMode = frameMode)
            output = rendered
            withContext(Dispatchers.IO) {
                val info = verifyVideo(requiredOrientation = orientation) { it.setDataSource(rendered.absolutePath) }
                if (sourceInfo.hasAudio && !info.hasAudio)
                    throw IOException("The converted video lost the original audio track.")
                if (!LandscapeExportSpec.retainsMedia(sourceInfo.durationUs, sourceInfo.hasAudio, info.durationUs, info.hasAudio))
                    throw IOException("The converted video duration does not match the original.")
            }
            return rendered
        } catch (failure: Throwable) {
            output?.delete()
            throw failure
        }
    }

    /** Full-length 16:9 export. No time clipping, edge cropping or speech-model dependency. */
    suspend fun exportLandscape(source: Uri, onProgress: (Float) -> Unit = {}): File {
        val sourceInfo = withContext(Dispatchers.IO) {
            inspectTracks { it.setDataSource(appContext, source, null) }
        }
        var output: File? = null
        try {
            val rendered = render(source, null, null, false, true, onProgress)
            output = rendered
            withContext(Dispatchers.IO) {
                val info = verifyVideo(requireLandscape = true) { it.setDataSource(rendered.absolutePath) }
                if (sourceInfo.hasAudio && !info.hasAudio)
                    throw IOException("The landscape export lost the original audio track.")
                // Allow ordinary encoder/container timestamp rounding, not truncated movies.
                if (!LandscapeExportSpec.retainsMedia(sourceInfo.durationUs, sourceInfo.hasAudio, info.durationUs, info.hasAudio))
                    throw IOException("The landscape export duration does not match the original video.")
            }
            return rendered
        } catch (failure: Throwable) {
            output?.delete()
            throw failure
        }
    }

    private suspend fun render(
        source: Uri,
        startMs: Long?,
        endMs: Long?,
        cropVertical: Boolean,
        stretchLandscape: Boolean,
        onProgress: (Float) -> Unit,
        videoBitrate: Int? = null,
        maxHeight: Int? = null,
        orientation: VideoOrientation? = null,
        frameMode: VideoFrameMode = VideoFrameMode.FIT
    ): File = withContext(Dispatchers.Main.immediate) {
        val outputDir = appContext.cacheDir.resolve("clip-exports").apply { mkdirs() }
        val output = outputDir.resolve("oaflix-clip-${UUID.randomUUID()}.mp4")
        val mediaItem = MediaItem.Builder().setUri(source).apply {
            if (startMs != null && endMs != null) {
                setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs).setEndPositionMs(endMs).build())
            }
        }.build()
        val editedMediaItem = EditedMediaItem.Builder(mediaItem)
            .setEffects(
                Effects(
                    emptyList(),
                    // Render the requested layout instead of relying on compressed-sample trimming.
                    // 720p is widely supported by Android's hardware encoders and players.
                    if (orientation != null) listOf(
                        Presentation.createForWidthAndHeight(
                            orientation.width,
                            orientation.height,
                            if (frameMode == VideoFrameMode.CROP) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                            else Presentation.LAYOUT_SCALE_TO_FIT
                        )
                    ) else if (stretchLandscape) listOf(
                        Presentation.createForWidthAndHeight(
                            LandscapeExportSpec.WIDTH,
                            LandscapeExportSpec.HEIGHT,
                            Presentation.LAYOUT_STRETCH_TO_FIT
                        )
                    ) else if (cropVertical) listOf(
                        Presentation.createForWidthAndHeight(
                            720,
                            1280,
                            Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                        )
                    ) else listOf(Presentation.createForHeight(maxHeight ?: 720))
                )
            )
            .build()
        val transformerBuilder = Transformer.Builder(appContext)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
        if (videoBitrate != null) {
            transformerBuilder.setEncoderFactory(
                DefaultEncoderFactory.Builder(appContext)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(videoBitrate).build())
                    .build()
            )
        }
        suspendCancellableCoroutine { continuation ->
            val transformer = transformerBuilder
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
                            IOException("MP4 export failed: ${exportException.message ?: "unsupported video format"}", exportException)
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

    private data class TrackInfo(val durationUs: Long, val hasAudio: Boolean)

    // Inspect the source without any decoding, transcription or changes to its URI.
    private fun inspectTracks(open: (MediaExtractor) -> Unit): TrackInfo {
        val extractor = MediaExtractor()
        try {
            open(extractor)
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val video = formats.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?: throw IOException("The selected file has no video track.")
            val duration = if (video.containsKey(MediaFormat.KEY_DURATION)) video.getLong(MediaFormat.KEY_DURATION) else -1L
            return TrackInfo(duration, formats.any { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true })
        } finally {
            extractor.release()
        }
    }

    // Inspect the actual MP4 container and a readable video sample, not just its filename.
    private fun verifyVideo(requireLandscape: Boolean = false, requiredOrientation: VideoOrientation? = null, open: (MediaExtractor) -> Unit): TrackInfo {
        val extractor = MediaExtractor()
        try {
            open(extractor)
            val videoTrack = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) == MimeTypes.VIDEO_H264
            } ?: throw IOException("Export did not produce a compatible H.264 video track.")
            val format = extractor.getTrackFormat(videoTrack)
            if (!format.containsKey(MediaFormat.KEY_DURATION) || format.getLong(MediaFormat.KEY_DURATION) <= 0L)
                throw IOException("The exported video has no valid duration.")
            if (requireLandscape || requiredOrientation != null) {
                val width = format.getInteger(MediaFormat.KEY_WIDTH)
                val height = format.getInteger(MediaFormat.KEY_HEIGHT)
                val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
                val expectedWidth = requiredOrientation?.width ?: LandscapeExportSpec.WIDTH
                val expectedHeight = requiredOrientation?.height ?: LandscapeExportSpec.HEIGHT
                val actualWidth = if (rotation % 180 == 90) height else width
                val actualHeight = if (rotation % 180 == 90) width else height
                if (actualWidth != expectedWidth || actualHeight != expectedHeight)
                    throw IOException("The export did not produce the expected ${expectedWidth} × ${expectedHeight} ${requiredOrientation?.label ?: "landscape"} video.")
            }
            val hasAudio = (0 until extractor.trackCount).any { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            extractor.selectTrack(videoTrack)
            if (extractor.sampleTime < 0L) throw IOException("The exported video contains no readable frames.")
            return TrackInfo(format.getLong(MediaFormat.KEY_DURATION), hasAudio)
        } finally {
            extractor.release()
        }
    }

    suspend fun copyTo(file: File, destination: Uri, requireLandscape: Boolean = false, requiredOrientation: VideoOrientation? = null) = withContext(Dispatchers.IO) {
        try {
            if (!file.isFile || file.length() <= 0L) throw IOException("The export is empty. Please export again.")
            val expected = verifyVideo(requireLandscape, requiredOrientation) { it.setDataSource(file.absolutePath) }
            val resolver = appContext.contentResolver
            // Explicitly truncate any previous content, and close the output before reopening it.
            val output = try {
                resolver.openOutputStream(destination, "rwt")
            } catch (_: FileNotFoundException) {
                resolver.openOutputStream(destination, "wt")
            } ?: throw IOException("The selected destination could not be opened.")
            val copied = output.use { stream ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(128 * 1024)
                    var total = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        stream.write(buffer, 0, count)
                        total += count
                    }
                    total
                }
            }
            if (copied != file.length()) throw IOException("The saved clip is incomplete. Please export again.")
            resolver.openAssetFileDescriptor(destination, "r")?.use { descriptor ->
                if (descriptor.length >= 0L && descriptor.length != copied)
                    throw IOException("The stored clip does not match the completed export.")
            }
            val saved = verifyVideo(requireLandscape, requiredOrientation) { it.setDataSource(appContext, destination, null) }
            if (requireLandscape && (saved.hasAudio != expected.hasAudio ||
                    saved.durationUs != expected.durationUs))
                throw IOException("The saved video does not match the completed export.")
        } finally {
            file.delete()
        }
    }
}
