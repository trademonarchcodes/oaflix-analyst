package com.devlyon.oaflixanalyst

import android.content.Context
import android.net.Uri
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

data class VideoAnalysisResult(
    val transcription: TranscriptionResult,
    val scenes: SceneAnalysisResult,
    val shortsCandidates: List<ShortsCandidate>,
    val visualLabels: List<VisualLabel>,
    val story: StorySuggestions
)

/**
 * Runs the local audio and visual-structure stages as one private job.
 * The selected source URI is opened read-only; all derived audio is cleaned in finally.
 */
class AnalysisRunner(context: Context, private val cancellation: AnalysisCancellation = AnalysisCancellation()) {
    private val appContext = context.applicationContext
    private val workspace = AnalysisWorkspace(appContext)
    private val models = WhisperModelManager(appContext)
    private val recognizer = WhisperCppRecognizer(cancellation)
    private val sceneAnalyzer = SceneChangeAnalyzer(appContext)
    private val visualAnalyzer = VisualContentAnalyzer(appContext)

    suspend fun analyse(
        source: Uri,
        durationMs: Long,
        modelId: String,
        onStage: (AnalysisPhase, String) -> Unit = { _, _ -> },
        onProgress: (Float) -> Unit = {}
    ): VideoAnalysisResult = withContext(Dispatchers.IO) {
        cancellation.check()
        coroutineContext.ensureActive()
        onStage(AnalysisPhase.PREPARATION, "Verifying offline speech model")
        val model = models.verifiedModelFile(modelId)
            ?: throw IllegalStateException("Download a Whisper model before starting analysis.")
        cancellation.check()
        coroutineContext.ensureActive()
        workspace.recoverAbandonedWork()
        val job = workspace.beginJob(source)
        try {
            coroutineContext.ensureActive()
            onStage(AnalysisPhase.PREPARATION, "Preparing audio")
            val wav = AudioToWavConverter.convert(appContext, source, job) { progress ->
                onProgress(progress.coerceIn(0f, 1f) * 0.25f)
            }
            coroutineContext.ensureActive()
            onStage(AnalysisPhase.SPEECH, "Recognising speech offline")
            val transcript = recognizer.transcribe(wav, model, null) { progress ->
                onProgress(0.25f + progress.coerceIn(0f, 1f) * 0.45f)
            }
            coroutineContext.ensureActive()
            onStage(AnalysisPhase.SCENES, "Detecting visual scene changes")
            val scenes = sceneAnalyzer.analyse(source, durationMs) { progress ->
                onProgress(0.70f + progress.coerceIn(0f, 1f) * 0.10f)
            }
            coroutineContext.ensureActive()
            onStage(AnalysisPhase.VISUAL, "Recognising objects and visual content on device")
            val labels = visualAnalyzer.analyse(source, durationMs) { progress ->
                onProgress(0.80f + progress.coerceIn(0f, 1f) * 0.18f)
            }
            coroutineContext.ensureActive()
            cancellation.check()
            onStage(AnalysisPhase.STORY, "Generating Shorts candidates and story suggestions")
            val shorts = ShortsCandidateSuggester.suggest(transcript.segments)
            val story = StorySuggestionEngine.suggest(transcript, labels)
            coroutineContext.ensureActive()
            cancellation.check()
            onProgress(1f)
            VideoAnalysisResult(transcript, scenes, shorts, labels, story)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            workspace.finishJob(job)
        }
    }
}

// Keep the rebased Analyst visual-analysis changes covered by pull-request compilation.
