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
    private val sceneAnalyzer = SceneChangeAnalyzer(appContext, cancellation)
    private val visualAnalyzer = VisualContentAnalyzer(appContext, cancellation)

    suspend fun analyse(
        source: Uri,
        durationMs: Long,
        modelId: String,
        subtitleUri: String? = null,
        onStage: (AnalysisPhase, String) -> Unit = { _, _ -> },
        onProgress: (Float) -> Unit = {}
    ): VideoAnalysisResult = withContext(Dispatchers.IO) {
        cancellation.check()
        coroutineContext.ensureActive()
        // The included sample can be analysed without a large speech model download.
        // This is a genuine frame scan, with a clearly marked manual-caption template.
        // Restrict this path to the bundled app-private practice copy.
        if (modelId == PRACTICE_MODEL) {
            val expected = File(appContext.filesDir, "practice/OAFLIX-Practice.mp4").canonicalFile
            require(source.scheme == "file" && source.path?.let { File(it).canonicalFile } == expected && expected.isFile) { "Select the built-in practice sample." }
            require(durationMs > 0L)
            onStage(AnalysisPhase.SCENES, "Scanning actual practice video frames")
            val scenes = sceneAnalyzer.analyse(source, durationMs) { onProgress(it * 0.85f) }
            coroutineContext.ensureActive(); cancellation.check()
            onStage(AnalysisPhase.STORY, "Preparing manual practice caption and clip range")
            val template = TranscriptionResult(null, listOf(SubtitleSegment(0,minOf(2000L,durationMs),"Replace this practice caption")), "manual-practice-template", PRACTICE_MODEL)
            val story = StorySuggestions("OAFLIX practice video: review the detected scene transitions and write your own synopsis.",
                "Manual training draft", "No speech recognition was run. Edit the caption and review the actual video before exporting.", emptyList(), emptyList())
            val candidates = listOf(ShortsCandidate(0,minOf(5000L,durationMs),0,0f,0,"Manual sample clip range"))
            onProgress(1f)
            return@withContext VideoAnalysisResult(template,scenes,candidates,emptyList(),story)
        }
        onStage(AnalysisPhase.PREPARATION, "Verifying offline speech model")
        val model = if (subtitleUri.isNullOrBlank()) {
            models.verifiedModelFile(modelId)
                ?: throw IllegalStateException("Import an SRT/VTT subtitle file or download an offline speech model before starting analysis.")
        } else null
        cancellation.check()
        coroutineContext.ensureActive()
        workspace.recoverAbandonedWork()
        val job = workspace.beginJob(source)
        try {
            coroutineContext.ensureActive()
            val transcript = if (!subtitleUri.isNullOrBlank()) {
                onStage(AnalysisPhase.SPEECH, "Importing existing subtitles (no speech model needed)")
                ImportedSubtitleReader.read(appContext, Uri.parse(subtitleUri), durationMs).also {
                    onProgress(0.70f)
                }
            } else {
                onStage(AnalysisPhase.PREPARATION, "Preparing audio")
                val wav = AudioToWavConverter.convert(
                    appContext, source, job,
                    onProgress = { progress -> onProgress(progress.coerceIn(0f, 1f) * 0.25f) },
                    cancellation = cancellation
                )
                coroutineContext.ensureActive()
                onStage(AnalysisPhase.SPEECH, "Recognising speech offline")
                recognizer.transcribe(wav, checkNotNull(model), null) { progress ->
                    onProgress(0.25f + progress.coerceIn(0f, 1f) * 0.45f)
                }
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
