package com.devlyon.oaflixanalyst

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.AtomicFile
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

data class AnalysisJobSnapshot(
    val status: String,
    val sourceUri: String,
    val sourceName: String,
    val durationMs: Long,
    val modelId: String,
    val subtitleUri: String? = null,
    val stage: String,
    val progress: Float,
    val error: String? = null,
    val transcription: TranscriptionResult? = null,
    val scenes: SceneAnalysisResult? = null,
    val shorts: List<ShortsCandidate> = emptyList(),
    val visualLabels: List<VisualLabel> = emptyList(),
    val story: StorySuggestions? = null,
    val operationId: String = "",
    val timing: AnalysisTiming? = null
) {
    val isBusy: Boolean get() = AnalysisRunPolicy.isBusy(status)
}

object AnalysisJobStore {
    private fun file(context: Context) = File(context.filesDir, "analysis-state/current.json")

    @Synchronized
    fun save(context: Context, snapshot: AnalysisJobSnapshot) {
        val target = file(context)
        target.parentFile?.mkdirs()
        val json = JSONObject()
            .put("status", snapshot.status)
            .put("operationId", snapshot.operationId)
            .put("sourceUri", snapshot.sourceUri)
            .put("sourceName", snapshot.sourceName)
            .put("durationMs", snapshot.durationMs)
            .put("modelId", snapshot.modelId)
            .put("subtitleUri", snapshot.subtitleUri ?: JSONObject.NULL)
            .put("stage", snapshot.stage)
            .put("progress", snapshot.progress.toDouble())
            .put("error", snapshot.error ?: JSONObject.NULL)
        snapshot.timing?.let { timing ->
            val durations = JSONObject()
            timing.completedPhaseMs.forEach { (phase, duration) -> durations.put(phase.name, duration) }
            json.put("timing", JSONObject()
                .put("startedAtMs", timing.startedAtMs)
                .put("checkpointAtMs", timing.checkpointAtMs)
                .put("activePhase", timing.activePhase?.name ?: JSONObject.NULL)
                .put("phaseStartedAtMs", timing.phaseStartedAtMs ?: JSONObject.NULL)
                .put("completedPhaseMs", durations)
                .put("finishedAtMs", timing.finishedAtMs ?: JSONObject.NULL))
        }
        snapshot.transcription?.let { transcript ->
            val captions = JSONArray()
            transcript.segments.forEach { captions.put(JSONObject().put("start", it.startMs).put("end", it.endMs).put("text", it.text)) }
            json.put("transcription", JSONObject()
                .put("language", transcript.detectedLanguage ?: JSONObject.NULL)
                .put("engine", transcript.engineId)
                .put("model", transcript.modelId)
                .put("segments", captions))
        }
        snapshot.scenes?.let { scene ->
            val changes = JSONArray()
            scene.changes.forEach { changes.put(JSONObject().put("time", it.timestampMs).put("difference", it.visualDifference.toDouble())) }
            json.put("scenes", JSONObject().put("sampledFrames", scene.sampledFrames)
                .put("interval", scene.samplingIntervalMs).put("changes", changes))
        }
        val candidates = JSONArray()
        snapshot.shorts.forEach { candidates.put(JSONObject().put("start", it.startMs).put("end", it.endMs)
            .put("count", it.captionCount).put("coverage", it.speechCoverage.toDouble())
            .put("score", it.highlightScore).put("reason", it.reason)) }
        json.put("shorts", candidates)
        val labels = JSONArray()
        snapshot.visualLabels.forEach { labels.put(JSONObject().put("text", it.text).put("confidence", it.confidence.toDouble()).put("time", it.timestampMs)) }
        json.put("visualLabels", labels)
        snapshot.story?.let { story ->
            json.put("story", JSONObject().put("synopsis", story.synopsis).put("shortDescription", story.shortDescription)
                .put("extendedDescription", story.extendedDescription).put("genres", JSONArray(story.genres))
                .put("keywords", JSONArray(story.keywords)).put("visualCategories", JSONArray(story.visualCategories)))
        }

        val atomic = AtomicFile(target)
        val stream = atomic.startWrite()
        try {
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
    }

    @Synchronized
    fun clear(context: Context) {
        val target = file(context)
        AtomicFile(target).delete()
        if (target.exists()) throw IOException("Could not clear the previous analysis state.")
    }

    @Synchronized
    fun load(context: Context): AnalysisJobSnapshot? = runCatching {
        val file = file(context)
        val json = JSONObject(String(AtomicFile(file).readFully(), Charsets.UTF_8))
        val transcriptJson = json.optJSONObject("transcription")
        val transcript = transcriptJson?.let { value ->
            val segments = value.getJSONArray("segments")
            val parsed = (0 until segments.length()).map { index ->
                val item = segments.getJSONObject(index)
                SubtitleSegment(item.getLong("start"), item.getLong("end"), item.getString("text"))
            }
            if (parsed.isEmpty()) null else TranscriptionResult(
                value.optString("language").takeUnless { it == "null" || it.isBlank() },
                parsed, value.getString("engine"), value.getString("model")
            )
        }
        val sceneJson = json.optJSONObject("scenes")
        val scene = sceneJson?.let { value ->
            val array = value.getJSONArray("changes")
            SceneAnalysisResult(value.getInt("sampledFrames"),
                (0 until array.length()).map { index ->
                    val item = array.getJSONObject(index)
                    SceneChange(item.getLong("time"), item.getDouble("difference").toFloat())
                }, value.getLong("interval"))
        }
        val shortsArray = json.optJSONArray("shorts") ?: JSONArray()
        val shorts = (0 until shortsArray.length()).map { index ->
            val item = shortsArray.getJSONObject(index)
            ShortsCandidate(item.getLong("start"), item.getLong("end"), item.getInt("count"), item.getDouble("coverage").toFloat(),
                item.optInt("score", 0), item.optString("reason", "Speech activity"))
        }
        val labelArray = json.optJSONArray("visualLabels") ?: JSONArray()
        val visualLabels = (0 until labelArray.length()).map { index ->
            val item = labelArray.getJSONObject(index)
            VisualLabel(item.getString("text"), item.optDouble("confidence").toFloat(), item.optLong("time"))
        }
        val storyJson = json.optJSONObject("story")
        val story = storyJson?.let { value ->
            fun strings(key: String): List<String> {
                val array = value.optJSONArray(key) ?: JSONArray()
                return (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }
            }
            StorySuggestions(value.optString("synopsis"), value.optString("shortDescription"),
                value.optString("extendedDescription"), strings("genres"), strings("keywords"), strings("visualCategories"))
        }
        AnalysisJobSnapshot(
            status = json.getString("status"),
            sourceUri = json.optString("sourceUri"),
            sourceName = json.optString("sourceName", "Selected video"),
            durationMs = json.optLong("durationMs"),
            modelId = json.optString("modelId"),
            subtitleUri = json.optString("subtitleUri").takeUnless { it.isBlank() || it == "null" },
            stage = json.optString("stage", "Ready"),
            progress = json.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f),
            error = json.optString("error").takeUnless { it == "null" || it.isBlank() },
            transcription = transcript, scenes = scene, shorts = shorts,
            visualLabels = visualLabels, story = story, operationId = json.optString("operationId"),
            timing = json.optJSONObject("timing")?.let(::readTiming)
        )
    }.getOrNull()

    // Older installs did not save timings. Keep their other saved results
    // intact rather than inventing durations from their current progress.
    private fun readTiming(json: JSONObject): AnalysisTiming? = runCatching {
        val start = json.getLong("startedAtMs")
        val checkpoint = json.getLong("checkpointAtMs")
        val active = if (json.isNull("activePhase")) null else AnalysisPhase.valueOf(json.getString("activePhase"))
        val phaseStart = if (json.isNull("phaseStartedAtMs")) null else json.getLong("phaseStartedAtMs")
        val finished = if (json.isNull("finishedAtMs")) null else json.getLong("finishedAtMs")
        require(start >= 0L && checkpoint >= start)
        require((active == null) == (phaseStart == null))
        require(phaseStart == null || phaseStart in start..checkpoint)
        require(finished == null || finished == checkpoint)
        val durationsJson = json.optJSONObject("completedPhaseMs") ?: JSONObject()
        val durations = AnalysisPhase.entries.mapNotNull { phase ->
            if (durationsJson.has(phase.name)) {
                val duration = durationsJson.getLong(phase.name)
                require(duration in 0L..(checkpoint - start))
                phase to duration
            } else null
        }.toMap()
        AnalysisTiming(start, checkpoint, active, phaseStart, durations, finished)
    }.getOrNull()
}

class AnalysisForegroundService : Service() {
    // Lifecycle and result publication stay on Android's main thread;
    // AnalysisRunner performs all heavy work on Dispatchers.IO.
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var serviceRun: ActiveAnalysis? = null
    private var latestStartId = 0

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_CANCEL -> {
                // Notification actions carry their job ID so an old notification
                // cannot cancel a newer video analysis.
                val id = intent.getStringExtra(EXTRA_OPERATION_ID)
                if (id != null) cancel(this, id)
                if (serviceRun == null) stopSelfResult(startId)
            }
            ACTION_START, null -> {
                val id = intent?.getStringExtra(EXTRA_OPERATION_ID)
                val run = synchronized(stateLock) {
                    activeRun?.takeIf { id == null || it.snapshot.operationId == id }
                        ?: restoreActiveRun(this@AnalysisForegroundService, id)
                }
                if (serviceRun != null) return START_NOT_STICKY
                if (run == null) {
                    // A queued command may outlive its process. Satisfy Android's
                    // foreground-start contract without restarting the old work.
                    runCatching { startAsForeground() }
                    runCatching { stopForegroundCompat() }
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }

                serviceRun = run
                var result: VideoAnalysisResult? = null
                var failure: String? = null
                try {
                    startAsForeground()
                    run.notifyCancelling = { runCatching { updateNotification("Cancelling analysis…", null, true) } }
                    if (run.cancellation.isRequested) updateNotification("Cancelling analysis…", null, true)
                    // Persist a recovery point even when a long native speech
                    // chunk doesn't report progress. UI ticks never write disk.
                    run.checkpointJob = serviceScope.launch {
                        while (isActive) {
                            delay(TIMING_CHECKPOINT_MS)
                            synchronized(stateLock) {
                                if (activeRun === run && run.snapshot.isBusy) {
                                    val previous = run.snapshot
                                    val timing = previous.timing?.checkpoint(SystemClock.elapsedRealtime())
                                    if (timing != previous.timing) updateRunSnapshot(this@AnalysisForegroundService, run, previous.copy(timing = timing))
                                }
                            }
                        }
                    }
                    run.job = serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            run.cancellation.check()
                            val snapshot = run.snapshot
                            result = AnalysisRunner(applicationContext, run.cancellation).analyse(
                                Uri.parse(snapshot.sourceUri), snapshot.durationMs, snapshot.modelId, snapshot.subtitleUri,
                                onStage = { phase, stage -> publishProgress(run, phase = phase, stage = stage) },
                                onProgress = { progress -> publishProgress(run, progress = progress) }
                            )
                        } catch (_: CancellationException) {
                            run.cancellation.request()
                        } catch (error: Exception) {
                            failure = error.message ?: "Analysis could not be completed."
                        } catch (error: LinkageError) {
                            failure = error.message ?: "The offline analysis engine could not be loaded."
                        } finally {
                            // If Android is tearing down this service, leave the durable
                            // running snapshot intact. START_STICKY will rehydrate it and
                            // restart the local analysis pipeline in the recreated service.
                            // Normal completion/cancellation still publishes terminal state.
                            if (!serviceBeingDestroyed) finishRun(run, result, failure)
                        }
                    }
                } catch (error: Exception) {
                    finishRun(run, null, error.message ?: "Could not start background analysis.")
                }
            }
        }
        // Android may recreate a killed process while this foreground operation is active.
        // The persisted job snapshot is used to restart the local pipeline.
        return START_STICKY
    }

    @Volatile private var serviceBeingDestroyed = false

    private fun publishProgress(
        run: ActiveAnalysis,
        phase: AnalysisPhase? = null,
        stage: String? = null,
        progress: Float? = null
    ) {
        synchronized(stateLock) {
            if (activeRun !== run || run.snapshot.status != "running" || run.cancellation.isRequested) return
            val previous = run.snapshot
            val nextProgress = progress?.coerceIn(0f, 1f) ?: previous.progress
            val nextStage = stage ?: previous.stage
            val percent = (nextProgress * 100).toInt()
            if (phase == null && stage == null && percent == (previous.progress * 100).toInt()) return
            val now = SystemClock.elapsedRealtime()
            val timing = previous.timing?.let { if (phase != null) it.enterPhase(phase, now) else it.checkpoint(now) }
            val next = previous.copy(stage = nextStage, progress = nextProgress, timing = timing)
            updateRunSnapshot(this, run, next)
            runCatching { updateNotification(nextStage, percent, true) }
        }
    }

    private fun finishRun(run: ActiveAnalysis, result: VideoAnalysisResult?, failure: String?) {
        val terminal = synchronized(stateLock) {
            if (activeRun !== run) return
            val previous = run.snapshot
            val terminalStatus = AnalysisRunPolicy.terminalStatus(run.cancellation.isRequested, result != null)
            val finishedTiming = previous.timing?.finish(SystemClock.elapsedRealtime(), succeeded = terminalStatus == "completed")
            val snapshot = when (terminalStatus) {
                "cancelled" -> cancelledSnapshot(previous, "Analysis cancelled")
                "completed" -> previous.copy(
                    status = "completed", stage = "Analysis complete", progress = 1f,
                    transcription = checkNotNull(result).transcription, scenes = result.scenes,
                    shorts = result.shortsCandidates, visualLabels = result.visualLabels,
                    story = result.story, error = null
                )
                else -> previous.copy(status = "failed", stage = "Analysis failed",
                    error = failure ?: "Analysis ended unexpectedly.")
            }
            val finalSnapshot = snapshot.copy(timing = finishedTiming)
            run.checkpointJob?.cancel()
            updateRunSnapshot(this, run, finalSnapshot)
            terminalFallback = finalSnapshot // survives a failed disk write for this process
            activeRun = null
            finalSnapshot
        }
        run.notifyCancelling = null
        serviceRun = null
        val finalElapsed = terminal.timing?.totalElapsedMs(SystemClock.elapsedRealtime())
        val finalNotification = terminal.stage + (finalElapsed?.let { " • " + formatAnalysisDuration(it) } ?: "")
        runCatching { updateNotification(finalNotification, if (terminal.status == "completed") 100 else null, false) }
        runCatching {
            postResultAlert(terminal.stage, when (terminal.status) {
                "completed" -> "Your video analysis is ready to review."
                "cancelled" -> "The video analysis was cancelled. Your original video is safe."
                else -> terminal.error ?: "OAFLIX Analyst could not complete this analysis."
            })
        }
        runCatching { stopForegroundCompat() }
        stopSelfResult(latestStartId)
    }

    private fun startAsForeground() {
        val notification = buildNotification("Preparing analysis", 0, true)
        if (Build.VERSION.SDK_INT >= 35) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(message: String, progress: Int?, ongoing: Boolean) {
        NotificationManagerCompat.from(this).notify(
            NOTIFICATION_ID,
            buildNotification(message, progress, ongoing)
        )
    }

    private fun buildNotification(message: String, progress: Int?, ongoing: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getService(
            this, 2, Intent(this, AnalysisForegroundService::class.java).setAction(ACTION_CANCEL)
                .putExtra(EXTRA_OPERATION_ID, serviceRun?.snapshot?.operationId)
                .setData(Uri.parse("oaflix-analyst://cancel/" + serviceRun?.snapshot?.operationId.orEmpty())),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("OAFLIX Analyst")
            .setContentText(message)
            .setContentIntent(openIntent)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (ongoing) {
            serviceRun?.snapshot?.timing?.let { timing ->
                // Android renders the live notification chronometer itself.
                val elapsed = timing.totalElapsedMs(SystemClock.elapsedRealtime())
                builder.setWhen(System.currentTimeMillis() - elapsed)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
            }
        }
        if (progress != null) builder.setProgress(100, progress.coerceIn(0, 100), false)
        if (ongoing && serviceRun?.snapshot?.status != "cancelling")
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
        return builder.build()
    }

    private fun postResultAlert(title: String, message: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) return
        val openIntent = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alert = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(message)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        NotificationManagerCompat.from(this).notify(RESULT_NOTIFICATION_ID, alert)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            val progress = NotificationChannel(CHANNEL_ID, "Video analysis progress", NotificationManager.IMPORTANCE_LOW)
            val alerts = NotificationChannel(ALERT_CHANNEL_ID, "Analysis results", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Heads-up alerts when video analysis completes, fails or is cancelled" }
            manager.createNotificationChannel(progress)
            manager.createNotificationChannel(alerts)
        }
    }

    private fun stopForegroundCompat() {
        // Detach the completed/cancelled notification so the result remains visible after the service stops.
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_DETACH)
        else @Suppress("DEPRECATION") stopForeground(false)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        // Do not convert an OS service teardown into a user cancellation.
        // The durable snapshot remains resumable when Android restarts this
        // START_STICKY foreground service.
        serviceBeingDestroyed = true
        serviceRun?.checkpointJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private class ActiveAnalysis(@Volatile var snapshot: AnalysisJobSnapshot) {
        val cancellation = AnalysisCancellation()
        var job: Job? = null
        var checkpointJob: Job? = null
        var notifyCancelling: (() -> Unit)? = null
    }

    companion object {
        const val ACTION_START = "com.devlyon.oaflixanalyst.action.START_ANALYSIS"
        const val ACTION_CANCEL = "com.devlyon.oaflixanalyst.action.CANCEL_ANALYSIS"
        const val EXTRA_OPERATION_ID = "operation_id"
        private const val CHANNEL_ID = "oaflix_analysis"
        private const val ALERT_CHANNEL_ID = "oaflix_analysis_alerts"
        private const val NOTIFICATION_ID = 4107
        private const val RESULT_NOTIFICATION_ID = 4108
        private const val TIMING_CHECKPOINT_MS = 10_000L

        // This service runs in the same process as MainActivity. A real live
        // operation, not a JSON status left behind by a crash, is authoritative.
        private val stateLock = Any()
        private var activeRun: ActiveAnalysis? = null
        private var terminalFallback: AnalysisJobSnapshot? = null

        private fun updateRunSnapshot(context: Context, run: ActiveAnalysis, snapshot: AnalysisJobSnapshot) {
            run.snapshot = snapshot
            runCatching { AnalysisJobStore.save(context, snapshot) }
                .onFailure { android.util.Log.e("OAFLIXAnalysis", "Could not persist analysis state", it) }
        }

        private fun cancelledSnapshot(snapshot: AnalysisJobSnapshot, stage: String) = snapshot.copy(
            status = "cancelled", stage = stage, progress = 0f, error = null, transcription = null,
            scenes = null, shorts = emptyList(), visualLabels = emptyList(), story = null
        )

        private fun restoreActiveRun(context: Context, expectedId: String?): ActiveAnalysis? {
            val saved = AnalysisJobStore.load(context) ?: return null
            if (expectedId != null && saved.operationId != expectedId) return null
            if (saved.status == "cancelling") {
                val stopped = cancelledSnapshot(saved, "Analysis stopped while Android was restarting it.")
                    .copy(timing = saved.timing?.interrupted())
                terminalFallback = stopped
                runCatching { AnalysisJobStore.save(context, stopped) }
                return null
            }
            if (saved.status != "running" || saved.sourceUri.isBlank()) return null

            // Rebase monotonic timestamps so time spent dead is not counted,
            // while previously completed work and elapsed stage time are retained.
            val now = SystemClock.elapsedRealtime()
            val resumedTiming = saved.timing?.let { previous ->
                val elapsedBeforeStop = previous.totalElapsedMs(previous.checkpointAtMs)
                val phase = previous.activePhase
                val phaseElapsed = phase?.let {
                    previous.phaseElapsedMs(it, previous.checkpointAtMs) ?: 0L
                } ?: 0L
                previous.copy(
                    startedAtMs = (now - elapsedBeforeStop).coerceAtLeast(0L),
                    checkpointAtMs = now,
                    phaseStartedAtMs = phase?.let { (now - phaseElapsed).coerceAtLeast(0L) },
                    finishedAtMs = null
                )
            } ?: AnalysisTiming.start(now)
            val restored = ActiveAnalysis(saved.copy(
                status = "running",
                // This recovery safely restarts the pipeline from its beginning;
                // never display the old run's percentage as live progress.
                progress = 0f,
                stage = "Restarting offline analysis…",
                timing = resumedTiming
            ))
            terminalFallback = null
            activeRun = restored
            runCatching { AnalysisJobStore.save(context, restored.snapshot) }
            return restored
        }

        fun recoverInterruptedWork(context: Context) = synchronized(stateLock) {
            if (activeRun != null) return@synchronized
            terminalFallback?.let {
                runCatching { AnalysisJobStore.save(context, it) }
                return@synchronized
            }
            val saved = AnalysisJobStore.load(context) ?: run {
                runCatching { AnalysisWorkspace(context).recoverAbandonedWork() }
                return@synchronized
            }

            // If the Activity starts before Android delivers a sticky-service
            // restart, take ownership of the persisted job here and explicitly
            // restart the foreground service. Re-running the local pipeline from
            // the beginning is safer than showing stale progress as if it resumed
            // at an arbitrary codec/model checkpoint.
            if (saved.status == "running" && saved.sourceUri.isNotBlank()) {
                val run = restoreActiveRun(context, saved.operationId)
                if (run != null) {
                    val intent = Intent(context, AnalysisForegroundService::class.java)
                        .setAction(ACTION_START)
                        .putExtra(EXTRA_OPERATION_ID, run.snapshot.operationId)
                    try {
                        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
                        else context.startService(intent)
                        return@synchronized
                    } catch (failure: Exception) {
                        val failed = run.snapshot.copy(
                            status = "failed",
                            stage = "Analysis could not restart",
                            error = failure.message ?: "Android did not allow background analysis to restart.",
                            timing = run.snapshot.timing?.finish(SystemClock.elapsedRealtime(), succeeded = false)
                        )
                        runCatching { AnalysisJobStore.save(context, failed) }
                        terminalFallback = failed
                        activeRun = null
                        runCatching { AnalysisWorkspace(context).recoverAbandonedWork() }
                        return@synchronized
                    }
                }
            }

            if (saved.status == "cancelling" ||
                AnalysisRunPolicy.restoreAfterInterruption(saved.status) != saved.status) {
                val recovered = cancelledSnapshot(saved, "Previous analysis was interrupted. Ready to restart.")
                    .copy(timing = saved.timing?.interrupted())
                terminalFallback = recovered
                runCatching { AnalysisJobStore.save(context, recovered) }
            }
            runCatching { AnalysisWorkspace(context).recoverAbandonedWork() }
        }

        fun currentSnapshot(context: Context): AnalysisJobSnapshot? = synchronized(stateLock) {
            activeRun?.snapshot ?: terminalFallback ?: AnalysisJobStore.load(context)
        }

        fun clearPrevious(context: Context) = synchronized(stateLock) {
            check(activeRun == null) { "Finish cancelling the current analysis first." }
            AnalysisJobStore.clear(context)
            terminalFallback = null
        }

        fun start(context: Context, initial: AnalysisJobSnapshot): AnalysisJobSnapshot = synchronized(stateLock) {
            check(activeRun == null) { "An analysis is still running or cancelling." }
            val snapshot = initial.copy(
                operationId = UUID.randomUUID().toString(),
                timing = AnalysisTiming.start(SystemClock.elapsedRealtime())
            )
            val run = ActiveAnalysis(snapshot)
            AnalysisJobStore.save(context, snapshot)
            terminalFallback = null
            activeRun = run
            val intent = Intent(context, AnalysisForegroundService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_OPERATION_ID, snapshot.operationId)
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            } catch (failure: Exception) {
                val failed = snapshot.copy(status = "failed", stage = "Analysis could not start", error = failure.message,
                    timing = snapshot.timing?.finish(SystemClock.elapsedRealtime(), succeeded = false))
                updateRunSnapshot(context, run, failed)
                terminalFallback = failed
                activeRun = null
                return@synchronized failed
            }
            snapshot
        }

        fun cancel(context: Context, expectedId: String? = null): AnalysisJobSnapshot? = synchronized(stateLock) {
            val run = activeRun
            if (run == null) {
                // Legacy installations may have persisted "running" despite
                // the service being killed. Cancel must recover this state too.
                recoverInterruptedWork(context)
                return@synchronized terminalFallback ?: AnalysisJobStore.load(context)
            }
            if (expectedId != null && expectedId != run.snapshot.operationId) return@synchronized run.snapshot
            if (!run.cancellation.isRequested) {
                val cancelling = run.snapshot.copy(status = "cancelling", stage = "Cancelling analysis…",
                    timing = run.snapshot.timing?.checkpoint(SystemClock.elapsedRealtime()))
                updateRunSnapshot(context, run, cancelling)
                run.cancellation.request()
                run.notifyCancelling?.invoke()
                // Do not cancel the coroutine thread while a platform MediaCodec or
                // ML Kit task owns buffers. The shared token stops work at safe
                // checkpoints; Whisper receives its native abort signal immediately.
                // Keep the run busy until its finally block releases all resources.
            }
            run.snapshot
        }
    }
}
