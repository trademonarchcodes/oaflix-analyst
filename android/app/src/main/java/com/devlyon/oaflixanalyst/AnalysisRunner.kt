package com.devlyon.oaflixanalyst

import android.content.Context
import android.net.Uri
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Runs one private, on-device speech-analysis job at a time.
 * Source media is accessed read-only; all derived audio is removed in finally.
 */
class AnalysisRunner(context: Context) {
    private val appContext = context.applicationContext
    private val workspace = AnalysisWorkspace(appContext)
    private val models = WhisperModelManager(appContext)
    private val recognizer = WhisperCppRecognizer()

    suspend fun transcribe(
        source: Uri,
        modelId: String,
        onStage: (String) -> Unit = {},
        onProgress: (Float) -> Unit = {}
    ): TranscriptionResult = withContext(Dispatchers.IO) {
        val model = models.modelFile(modelId)
            ?: throw IllegalStateException("Download a Whisper model before starting analysis.")
        val job = workspace.beginJob(source)
        try {
            coroutineContext.ensureActive()
            onStage("Preparing audio")
            val wav = AudioToWavConverter.convert(appContext, source, job) { progress ->
                onProgress(progress.coerceIn(0f, 1f) * 0.35f)
            }
            coroutineContext.ensureActive()
            onStage("Recognising speech offline")
            recognizer.transcribe(wav, model, null) { progress ->
                onProgress(0.35f + progress.coerceIn(0f, 1f) * 0.65f)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            workspace.finishJob(job)
        }
    }
}
