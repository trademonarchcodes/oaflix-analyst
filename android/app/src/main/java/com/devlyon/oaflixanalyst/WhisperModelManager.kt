package com.devlyon.oaflixanalyst

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** User-controlled, resumable downloads for pinned multilingual whisper.cpp models. */
class WhisperModelManager(context: Context) {
    private val appContext = context.applicationContext
    private val modelRoot = File(appContext.filesDir, MODEL_DIRECTORY).canonicalFile

    data class ModelSpec(
        val id: String,
        val displayName: String,
        val fileName: String,
        val downloadUrl: String,
        val expectedBytes: Long,
        val sha256: String,
        val description: String
    )

    data class InstalledModel(val spec: ModelSpec, val file: File, val sizeBytes: Long)
    data class DownloadProgress(val modelId: String, val downloadedBytes: Long, val totalBytes: Long, val fraction: Float)

    val availableModels = listOf(
        ModelSpec(
            "whisper-tiny-multilingual", "Whisper Tiny · Multilingual", "ggml-tiny.bin",
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/fb5ed9369c26eaf08392504d8446da431e0fffb9/ggml-tiny.bin",
            77_691_713L, "be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21",
            "About 78 MB · smaller storage and memory footprint"
        ),
        ModelSpec(
            "whisper-base-multilingual", "Whisper Base · Multilingual", "ggml-base.bin",
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/0b364b566045a405be7225ee1e415a073e04da77/ggml-base.bin",
            147_951_465L, "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe",
            "About 148 MB · higher-capacity multilingual model"
        )
,
        ModelSpec(
            "whisper-small-multilingual", "Whisper Small · Multilingual", "ggml-small.bin",
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-small.bin",
            487_601_967L, "1be3a9b2063867b937e64e2ec7483364a79917e157fa98c5d94b5c1fffea987b",
            "About 488 MB · improved recognition quality; needs more memory and storage"
        ),
        ModelSpec(
            "whisper-medium-q5-multilingual", "Whisper Medium Q5 · Multilingual", "ggml-medium-q5_0.bin",
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-medium-q5_0.bin",
            539_212_467L, "19fea4b380c3a618ec4723c3eef2eb785ffba0d0538cf43f8f235e7b3b34220f",
            "About 539 MB · higher-capacity quantized model; needs substantial memory and storage"
        )
    )

    fun installedModels(): List<InstalledModel> {
        ensureModelRoot()
        return availableModels.mapNotNull { spec ->
            val file = File(modelRoot, spec.fileName)
            if (file.isFile && file.length() == spec.expectedBytes) InstalledModel(spec, file, file.length()) else null
        }
    }

    fun modelFile(modelId: String): File? {
        val spec = availableModels.firstOrNull { it.id == modelId } ?: return null
        val file = File(modelRoot, spec.fileName)
        return file.takeIf { it.isFile && it.length() == spec.expectedBytes }
    }

    /** Re-check the full pinned digest immediately before inference, not just the file size. */
    suspend fun verifiedModelFile(modelId: String): File? = withContext(Dispatchers.IO) {
        val spec = availableModels.firstOrNull { it.id == modelId } ?: return@withContext null
        ensureModelRoot()
        val file = File(modelRoot, spec.fileName)
        if (!file.isFile || file.length() != spec.expectedBytes) return@withContext null
        if (!sha256(file).equals(spec.sha256, ignoreCase = true)) {
            file.delete()
            throw IOException("The installed model failed its integrity check and was removed. Download it again.")
        }
        file
    }

    /** Call only after an explicit user action. A network interruption leaves a resumable .part file. */
    suspend fun download(
        modelId: String,
        onProgress: (DownloadProgress) -> Unit = {}
    ): InstalledModel = withContext(Dispatchers.IO) {
        val spec = availableModels.firstOrNull { it.id == modelId }
            ?: throw IllegalArgumentException("That Whisper model is not available.")
        ensureModelRoot()
        val destination = File(modelRoot, spec.fileName)
        val partial = File(modelRoot, spec.fileName + ".part")

        if (destination.isFile) {
            if (destination.length() == spec.expectedBytes && sha256(destination) == spec.sha256) {
                return@withContext InstalledModel(spec, destination, destination.length())
            }
            if (!destination.delete()) throw IOException("The invalid existing model could not be replaced.")
        }

        var offset = partial.length()
        if (offset > spec.expectedBytes) {
            if (!partial.delete()) throw IOException("The invalid partial model file could not be reset.")
            offset = 0L
        }
        val requiredBytes = (spec.expectedBytes - offset).coerceAtLeast(0L) + 12L * 1024L * 1024L
        val freeBytes = StatFs(modelRoot.path).availableBytes
        if (freeBytes < requiredBytes) {
            val neededMb = (requiredBytes - freeBytes + 1_048_575L) / 1_048_576L
            throw IOException("Not enough free storage. Please free at least " + neededMb + " MB and retry.")
        }

        val coroutine = currentCoroutineContext()
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(spec.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OAFLIX-Analyst-Android")
                if (offset > 0L) setRequestProperty("Range", "bytes=" + offset + "-")
            }
            val response = connection.responseCode
            when {
                response == HttpURLConnection.HTTP_PARTIAL -> {
                    val contentRange = connection.getHeaderField("Content-Range")
                    if (contentRange == null || !contentRange.startsWith("bytes " + offset + "-")) {
                        partial.delete()
                        throw IOException("The server returned an invalid resume range. Retry the download.")
                    }
                }
                response == HttpURLConnection.HTTP_OK -> offset = 0L // Server ignored Range; restart instead of appending.
                response == 416 -> {
                    if (partial.length() == spec.expectedBytes && sha256(partial) == spec.sha256) {
                        if (!partial.renameTo(destination)) throw IOException("Could not install the verified model.")
                        return@withContext InstalledModel(spec, destination, destination.length())
                    }
                    partial.delete()
                    throw IOException("The saved download cannot be resumed. Tap Download again.")
                }
                else -> throw IOException("Model download failed (HTTP " + response + "). Check your connection and retry.")
            }

            var downloaded = offset
            connection.inputStream.use { input ->
                RandomAccessFile(partial, "rw").use { output ->
                    if (offset == 0L) output.setLength(0L)
                    output.seek(offset)
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        coroutine.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        if (downloaded + count > spec.expectedBytes) {
                            throw IOException("The model download exceeded its published size.")
                        }
                        output.write(buffer, 0, count)
                        downloaded += count
                        onProgress(
                            DownloadProgress(
                                spec.id, downloaded, spec.expectedBytes,
                                (downloaded.toDouble() / spec.expectedBytes).toFloat().coerceIn(0f, 1f)
                            )
                        )
                    }
                    output.fd.sync()
                }
            }

            if (partial.length() != spec.expectedBytes) {
                throw IOException("The model download is incomplete. Retry to resume it.")
            }
            if (!sha256(partial).equals(spec.sha256, ignoreCase = true)) {
                partial.delete()
                throw IOException("Model integrity verification failed. The downloaded file was discarded.")
            }
            if (destination.exists() && !destination.delete()) throw IOException("Could not replace the previous model.")
            if (!partial.renameTo(destination)) throw IOException("The verified model could not be installed.")
            onProgress(DownloadProgress(spec.id, spec.expectedBytes, spec.expectedBytes, 1f))
            InstalledModel(spec, destination, destination.length())
        } finally {
            connection?.disconnect()
        }
    }

    fun deleteModel(modelId: String): Boolean {
        val spec = availableModels.firstOrNull { it.id == modelId } ?: return false
        val installed = File(modelRoot, spec.fileName)
        val partial = File(modelRoot, spec.fileName + ".part")
        return (!installed.exists() || installed.delete()) && (!partial.exists() || partial.delete())
    }

    private fun ensureModelRoot() {
        val filesRoot = appContext.filesDir.canonicalFile
        if (!modelRoot.path.startsWith(filesRoot.path + File.separator)) {
            throw SecurityException("Invalid model storage location.")
        }
        if (!modelRoot.exists() && !modelRoot.mkdirs()) throw IOException("Could not create private model storage.")
        if (!modelRoot.isDirectory) throw IOException("Private model storage is not a directory.")
    }

    private suspend fun sha256(file: File): String {
        val coroutine = kotlinx.coroutines.currentCoroutineContext()
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                coroutine.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object { private const val MODEL_DIRECTORY = "oaflix-whisper-models" }
}
