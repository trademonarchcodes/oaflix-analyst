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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

data class AnalysisJobSnapshot(
    val status: String,
    val sourceUri: String,
    val sourceName: String,
    val durationMs: Long,
    val modelId: String,
    val stage: String,
    val progress: Float,
    val error: String? = null,
    val transcription: TranscriptionResult? = null,
    val scenes: SceneAnalysisResult? = null,
    val shorts: List<ShortsCandidate> = emptyList(),
    val visualLabels: List<VisualLabel> = emptyList(),
    val story: StorySuggestions? = null
)

object AnalysisJobStore {
    private fun file(context: Context) = File(context.filesDir, "analysis-state/current.json")

    @Synchronized
    fun save(context: Context, snapshot: AnalysisJobSnapshot) {
        val target = file(context)
        target.parentFile?.mkdirs()
        val json = JSONObject()
            .put("status", snapshot.status)
            .put("sourceUri", snapshot.sourceUri)
            .put("sourceName", snapshot.sourceName)
            .put("durationMs", snapshot.durationMs)
            .put("modelId", snapshot.modelId)
            .put("stage", snapshot.stage)
            .put("progress", snapshot.progress.toDouble())
            .put("error", snapshot.error ?: JSONObject.NULL)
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

        val temp = File(target.parentFile, "current.json.tmp")
        temp.writeText(json.toString(), Charsets.UTF_8)
        if (target.exists() && !target.delete()) throw IOException("Could not replace saved analysis state.")
        if (!temp.renameTo(target)) throw IOException("Could not save analysis state.")
    }

    @Synchronized
    fun clear(context: Context) {
        val target = file(context)
        if (target.exists() && !target.delete()) throw IOException("Could not clear the previous analysis state.")
    }

    @Synchronized
    fun load(context: Context): AnalysisJobSnapshot? = runCatching {
        val file = file(context)
        if (!file.isFile) return null
        val json = JSONObject(file.readText(Charsets.UTF_8))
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
            stage = json.optString("stage", "Ready"),
            progress = json.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f),
            error = json.optString("error").takeUnless { it == "null" || it.isBlank() },
            transcription = transcript, scenes = scene, shorts = shorts,
            visualLabels = visualLabels, story = story
        )
    }.getOrNull()
}

class AnalysisForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var analysisJob: Job? = null
    private var lastPersistedProgress = -1

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                analysisJob?.cancel()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (analysisJob?.isActive == true) return START_NOT_STICKY
                val source = intent.getStringExtra(EXTRA_SOURCE_URI) ?: return START_NOT_STICKY
                val name = intent.getStringExtra(EXTRA_SOURCE_NAME) ?: "Selected video"
                val duration = intent.getLongExtra(EXTRA_DURATION, 0L)
                val model = intent.getStringExtra(EXTRA_MODEL_ID) ?: return START_NOT_STICKY
                if (duration <= 0L) return START_NOT_STICKY

                val initial = AnalysisJobSnapshot("running", source, name, duration, model, "Starting analysis", 0f)
                AnalysisJobStore.save(this, initial)
                startAsForeground()
                analysisJob = serviceScope.launch {
                    try {
                        val result = AnalysisRunner(applicationContext).analyse(
                            Uri.parse(source), duration, model,
                            onStage = { stage -> updateSnapshot(stage = stage) },
                            onProgress = { progress -> updateSnapshot(progress = progress) }
                        )
                        val previous = AnalysisJobStore.load(this@AnalysisForegroundService) ?: initial
                        val completed = previous.copy(
                            status = "completed", stage = "Analysis complete", progress = 1f,
                            transcription = result.transcription, scenes = result.scenes, shorts = result.shortsCandidates,
                            visualLabels = result.visualLabels, story = result.story, error = null
                        )
                        AnalysisJobStore.save(this@AnalysisForegroundService, completed)
                        updateNotification("Analysis complete", 100, false)
                        postResultAlert("Analysis complete", "Your video analysis is ready to review.")
                    } catch (cancelled: CancellationException) {
                        updateSnapshot(status = "cancelled", stage = "Analysis cancelled")
                        updateNotification("Analysis cancelled", null, false)
                        postResultAlert("Analysis cancelled", "The video analysis was cancelled.")
                        throw cancelled
                    } catch (failure: Exception) {
                        updateSnapshot(status = "failed", stage = "Analysis failed", error = failure.message ?: "Analysis could not be completed.")
                        updateNotification("Analysis failed", null, false)
                        postResultAlert("Analysis failed", failure.message ?: "OAFLIX Analyst could not complete this analysis.")
                    } finally {
                        stopForegroundCompat()
                        stopSelf(startId)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun updateSnapshot(
        status: String? = null,
        stage: String? = null,
        progress: Float? = null,
        error: String? = null
    ) {
        val previous = AnalysisJobStore.load(this) ?: return
        val nextProgress = progress?.coerceIn(0f, 1f) ?: previous.progress
        val nextStage = stage ?: previous.stage
        val nextStatus = status ?: previous.status
        val percent = (nextProgress * 100).toInt()
        if (status == null && stage == null && percent == lastPersistedProgress) return
        lastPersistedProgress = percent
        val next = previous.copy(status = nextStatus, stage = nextStage, progress = nextProgress, error = error ?: previous.error)
        AnalysisJobStore.save(this, next)
        updateNotification(nextStage, percent, nextStatus == "running")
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
            this, 2, Intent(this, AnalysisForegroundService::class.java).setAction(ACTION_CANCEL),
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
        if (progress != null) builder.setProgress(100, progress.coerceIn(0, 100), false)
        if (ongoing) builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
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
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.devlyon.oaflixanalyst.action.START_ANALYSIS"
        const val ACTION_CANCEL = "com.devlyon.oaflixanalyst.action.CANCEL_ANALYSIS"
        const val EXTRA_SOURCE_URI = "source_uri"
        const val EXTRA_SOURCE_NAME = "source_name"
        const val EXTRA_DURATION = "duration_ms"
        const val EXTRA_MODEL_ID = "model_id"
        private const val CHANNEL_ID = "oaflix_analysis"
        private const val ALERT_CHANNEL_ID = "oaflix_analysis_alerts"
        private const val NOTIFICATION_ID = 4107
        private const val RESULT_NOTIFICATION_ID = 4108

        fun start(context: Context, source: Uri, name: String, durationMs: Long, modelId: String) {
            val intent = Intent(context, AnalysisForegroundService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_SOURCE_URI, source.toString())
                .putExtra(EXTRA_SOURCE_NAME, name)
                .putExtra(EXTRA_DURATION, durationMs)
                .putExtra(EXTRA_MODEL_ID, modelId)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        fun cancel(context: Context) {
            context.startService(Intent(context, AnalysisForegroundService::class.java).setAction(ACTION_CANCEL))
        }
    }
}
