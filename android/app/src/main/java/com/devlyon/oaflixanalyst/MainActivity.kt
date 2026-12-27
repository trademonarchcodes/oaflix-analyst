package com.devlyon.oaflixanalyst

import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.toArgb
import android.app.Activity
import android.content.Intent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import org.json.JSONArray

private val Night = Color(0xFF070B14)
private val Panel = Color(0xFF101827)
private val PanelSoft = Color(0xFF131F31)
private val Blue = Color(0xFF258CFF)
private val BlueBright = Color(0xFF55B4FF)
private val White = Color(0xFFF4F7FC)
private val Muted = Color(0xFF91A0B5)
private val Line = Color(0xFF23334A)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(7, 11, 20)
        window.navigationBarColor = android.graphics.Color.rgb(7, 11, 20)
        // Never delete a workspace still being used by a live foreground service.
        runCatching { AnalysisForegroundService.recoverInterruptedWork(this) }
        setContent { AnalystApp(this@MainActivity) }
    }
}

private const val ANALYST_SUPABASE_URL = "https://ucmjkynbsuwvaqtfzrcq.supabase.co"
private const val ANALYST_SUPABASE_KEY = "sb_publishable_M-YFR6WlHVbmPQiq6GY3Yg_-6ec8GOP"

private data class AnalystAuthSession(val accessToken: String, val refreshToken: String, val email: String, val role: String)

private object AnalystAuth {
    private fun request(path: String, method: String = "GET", token: String? = null, body: JSONObject? = null): Pair<Int, String> {
        val c = URL(ANALYST_SUPABASE_URL + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.setRequestProperty("apikey", ANALYST_SUPABASE_KEY)
        c.setRequestProperty("Accept", "application/json")
        if (!token.isNullOrBlank()) c.setRequestProperty("Authorization", "Bearer " + token)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        return try {
            val status = c.responseCode
            val stream = if (status in 200..299) c.inputStream else c.errorStream
            status to (stream?.bufferedReader()?.use { it.readText() } ?: "")
        } finally { c.disconnect() }
    }

    fun signIn(email: String, password: String): AnalystAuthSession {
        val (status, raw) = request("/auth/v1/token?grant_type=password", "POST", body = JSONObject().put("email", email).put("password", password))
        val auth = runCatching { JSONObject(raw) }.getOrNull()
        if (status !in 200..299 || auth == null) {
            val message = auth?.optString("msg").takeUnless { it.isNullOrBlank() }
                ?: auth?.optString("message").takeUnless { it.isNullOrBlank() }
                ?: "Sign-in failed. Check your email and password."
            throw IOException(message)
        }
        return verify(auth.getString("access_token"), auth.optString("refresh_token"), email)
    }

    fun restore(access: String, refresh: String, fallbackEmail: String): AnalystAuthSession {
        val current = runCatching { verify(access, refresh, fallbackEmail) }.getOrNull()
        if (current != null) return current
        if (refresh.isBlank()) throw IOException("Your session has expired. Please sign in again.")
        val (status, raw) = request("/auth/v1/token?grant_type=refresh_token", "POST", body = JSONObject().put("refresh_token", refresh))
        val auth = runCatching { JSONObject(raw) }.getOrNull()
        if (status !in 200..299 || auth == null) throw IOException("Your session has expired. Please sign in again.")
        return verify(auth.getString("access_token"), auth.optString("refresh_token", refresh), fallbackEmail)
    }

    private fun verify(access: String, refresh: String, fallbackEmail: String): AnalystAuthSession {
        val (userStatus, userRaw) = request("/auth/v1/user", token = access)
        val user = runCatching { JSONObject(userRaw) }.getOrNull()
        if (userStatus !in 200..299 || user == null) throw IOException("Your session is invalid. Please sign in again.")
        val userId = user.optString("id")
        if (userId.isBlank()) throw IOException("The signed-in account could not be verified.")
        val path = "/rest/v1/studio_memberships?select=role,status&user_id=eq.$userId&limit=1"
        val (membershipStatus, membershipRaw) = request(path, token = access)
        val memberships = runCatching { JSONArray(membershipRaw) }.getOrNull()
        if (membershipStatus !in 200..299 || memberships == null || memberships.length() == 0) {
            throw IOException("This account does not have an MANIFEST Studio creator or administrator membership.")
        }
        val membership = memberships.getJSONObject(0)
        val role = membership.optString("role")
        if (membership.optString("status") != "active") throw IOException("Your MANIFEST Studio membership is suspended. Contact an administrator.")
        if (role !in setOf("creator", "super_admin")) throw IOException("Manifest Ai access is limited to active creators and super administrators.")
        return AnalystAuthSession(access, refresh, user.optString("email", fallbackEmail), role)
    }
}

private enum class Screen { HOME, ANALYSIS, RESULTS, SHORTS, MODELS, SETTINGS }

private data class ClipExportRequest(val startMs: Long, val endMs: Long, val fileName: String, val cropVertical: Boolean)

// Editor state is separate from the analysis service's immutable results.
private data class AnalystEditChange(val key: String, val before: String, val after: String) {
    val section: String get() = when {
        key == "story" -> "Overview"
        key == "shorts" -> "Shorts"
        else -> "Edit"
    }
    fun json() = JSONObject().put("key", key).put("before", before).put("after", after)
    companion object {
        fun parse(value: JSONObject) = AnalystEditChange(value.getString("key"), value.getString("before"), value.getString("after"))
    }
}

private fun editStoryJson(story: StorySuggestions?, genres: String, keywords: String): String =
    if (story == null) "" else JSONObject().put("synopsis", story.synopsis)
        .put("advisory", story.shortDescription).put("description", story.extendedDescription)
        .put("genreText", genres).put("keywordText", keywords)
        .put("visual", JSONArray(story.visualCategories)).toString()

private fun readEditStory(raw: String): Triple<StorySuggestions?, String, String> {
    if (raw.isBlank()) return Triple(null, "", "")
    val value = JSONObject(raw)
    val genres = value.optString("genreText")
    val keywords = value.optString("keywordText")
    val visual = value.optJSONArray("visual") ?: JSONArray()
    fun tags(text: String) = text.split(",").map(String::trim).filter(String::isNotBlank)
    return Triple(StorySuggestions(value.optString("synopsis"), value.optString("advisory"),
        value.optString("description"), tags(genres), tags(keywords),
        (0 until visual.length()).map { visual.optString(it) }), genres, keywords)
}

private data class AnalystCaptionDraft(val start: String, val end: String, val text: String) {
    fun validSegment(): SubtitleSegment? {
        val a = start.toLongOrNull() ?: return null
        val b = end.toLongOrNull() ?: return null
        return if (a >= 0 && b > a && text.isNotBlank()) SubtitleSegment(a, b, text) else null
    }
    companion object {
        fun from(segment: SubtitleSegment) = AnalystCaptionDraft(segment.startMs.toString(), segment.endMs.toString(), segment.text)
    }
}

private fun editCaptionJson(segment: AnalystCaptionDraft): String = JSONObject()
    .put("start", segment.start).put("end", segment.end).put("text", segment.text).toString()

private fun readEditCaption(raw: String): AnalystCaptionDraft = JSONObject(raw).let {
    AnalystCaptionDraft(it.optString("start"), it.optString("end"), it.optString("text"))
}

private fun editShortsJson(start: String, end: String, vertical: Boolean): String =
    JSONObject().put("start", start).put("end", end).put("vertical", vertical).toString()

private fun editorProjectKey(email: String, snapshot: AnalysisJobSnapshot): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    fun add(value: String) { digest.update(value.toByteArray(Charsets.UTF_8)); digest.update(byteArrayOf(0)) }
    add(email.trim().lowercase(java.util.Locale.ROOT)); add(snapshot.sourceUri); add(snapshot.durationMs.toString()); add(snapshot.modelId)
    snapshot.transcription?.segments?.forEach { add(it.startMs.toString()); add(it.endMs.toString()); add(it.text) }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

@Composable
private fun AnalystApp(activity: android.app.Activity) {
    var screen by remember { mutableStateOf(Screen.HOME) }
    var selectedVideo by remember { mutableStateOf<Uri?>(null) }
    var selectedName by remember { mutableStateOf("No video selected") }
    var resultTab by remember { mutableStateOf("Overview") }
    var inspection by remember { mutableStateOf<VideoInspection?>(null) }
    var inspectionError by remember { mutableStateOf<String?>(null) }
    var selectionMessage by remember { mutableStateOf<String?>(null) }
    val inspectionMutex = remember { Mutex() }
    val context = LocalContext.current
    val selectionPrefs = remember(context) { context.getSharedPreferences("oaflix_analyst_selected_video", android.content.Context.MODE_PRIVATE) }
    val authPrefs = remember(context) { context.getSharedPreferences("oaflix_analyst_session", android.content.Context.MODE_PRIVATE) }
    var authSession by remember { mutableStateOf<AnalystAuthSession?>(null) }
    var restoredFirstRunSession by remember { mutableStateOf(authPrefs.getString("access", "").orEmpty().isNotBlank()) }
    var guideRevision by remember { mutableIntStateOf(0) }
    val guide = remember(authSession?.email,authSession?.role) {
        authSession?.let { session ->
            WalkthroughSession(context,session.email.lowercase(),"analyst."+session.role,analystWalkthroughSteps,false){guideRevision++}
        }
    }
    var firstRunRevision by remember { mutableIntStateOf(0) }
    val firstRun = remember(authSession?.email, authSession?.role) {
        authSession?.let { session ->
            FirstRunOnboarding(
                activity, session.email.lowercase(), "analyst." + session.role,
                FirstRunOnboarding.isExistingRestoredInstall(activity, restoredFirstRunSession)
            ) { firstRunRevision++ }
        }
    }
    val firstRunBlocksApp = firstRunRevision.let { firstRun?.blocksApp == true }
    val firstRunStage = firstRunRevision.let { firstRun?.stage }
    val rawGuideStep = guideRevision.let { guide?.current }
    DisposableEffect(firstRun) { onDispose { firstRun?.dismiss() } }
    LaunchedEffect(firstRun, firstRunRevision, rawGuideStep) {
        firstRun?.synchronize(rawGuideStep != null, false)
    }
    var previousFirstRunStage by remember(firstRun) { mutableStateOf(firstRunStage) }
    LaunchedEffect(firstRunStage) {
        if (previousFirstRunStage == 5 && firstRunStage == 6) screen = Screen.HOME
        previousFirstRunStage = firstRunStage
    }
    val guideUi = guide?.takeUnless { firstRunBlocksApp }?.let {WalkthroughUi(it,guideRevision,true)}
    var authChecking by remember { mutableStateOf(true) }
    var authMessage by remember { mutableStateOf<String?>(null) }
    var authBusy by remember { mutableStateOf(false) }
    var analystUpdateVersion by remember { mutableStateOf<String?>(null) }
    var analystUpdateUrl by remember { mutableStateOf<String?>(null) }
    var analystUpdateMandatory by remember { mutableStateOf(false) }
    var analystUpdateDownloadId by remember { mutableStateOf<Long?>(null) }
    var analystUpdateReadyUri by remember { mutableStateOf<Uri?>(null) }
    var analystUpdateMessage by remember { mutableStateOf("Checking for updates…") }
    var updateCheckNonce by remember { mutableIntStateOf(0) }
    var updateCheckRunning by remember { mutableStateOf(true) }
    var analystUpdateProgress by remember { mutableFloatStateOf(0f) }
    var analystUpdateDownloadedBytes by remember { mutableLongStateOf(0L) }
    var analystUpdateTotalBytes by remember { mutableLongStateOf(-1L) }
    fun deferAnalystUpdate() {
        if (analystUpdateVersion.isNullOrBlank()) return
        val prefs = context.getSharedPreferences("oaflix_analyst_update_alerts", android.content.Context.MODE_PRIVATE)
        prefs.edit()
            .putInt("defer_count", prefs.getInt("defer_count", 0) + 1)
            .putString("last_deferred_version", analystUpdateVersion)
            .apply()
        analystUpdateVersion = null
    }
    val scope = rememberCoroutineScope()
    @Suppress("DEPRECATION")
    val playStoreInstalled = remember(context) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName == "com.android.vending"
            else context.packageManager.getInstallerPackageName(context.packageName) == "com.android.vending"
        }.getOrDefault(false)
    }
    val playUpdateManager = remember(context) { AppUpdateManagerFactory.create(context) }
    var playUpdateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    val modelManager = remember(context) { WhisperModelManager(context) }
    var installedModelIds by remember { mutableStateOf(emptySet<String>()) }
    var activeDownloadId by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var modelError by remember { mutableStateOf<String?>(null) }
    var modelMessage by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var selectedModelId by remember { mutableStateOf<String?>(null) }
    var transcription by remember { mutableStateOf<TranscriptionResult?>(null) }
    var captionDrafts by remember { mutableStateOf<List<AnalystCaptionDraft>>(emptyList()) }
    val editedSegments = remember(captionDrafts) { captionDrafts.mapNotNull { it.validSegment() } }
    var sceneAnalysis by remember { mutableStateOf<SceneAnalysisResult?>(null) }
    var shortsCandidates by remember { mutableStateOf<List<ShortsCandidate>>(emptyList()) }
    var visualLabels by remember { mutableStateOf<List<VisualLabel>>(emptyList()) }
    var storySuggestions by remember { mutableStateOf<StorySuggestions?>(null) }
    var genreText by remember { mutableStateOf("") }
    var keywordText by remember { mutableStateOf("") }
    var shortsStartText by remember { mutableStateOf("0") }
    var shortsEndText by remember { mutableStateOf("0") }
    var cropVertical by remember { mutableStateOf(true) }
    val editorPrefs = remember(context) { context.getSharedPreferences("oaflix_analyst_editor_drafts", android.content.Context.MODE_PRIVATE) }
    var activeDraftKey by remember { mutableStateOf<String?>(null) }
    var undoEdits by remember { mutableStateOf<List<AnalystEditChange>>(emptyList()) }
    var redoEdits by remember { mutableStateOf<List<AnalystEditChange>>(emptyList()) }
    var editSaveStatus by remember { mutableStateOf("Auto-save on") }
    var aiGenerating by remember { mutableStateOf(false) }
    var aiError by remember { mutableStateOf<String?>(null) }
    var analysisSnapshot by remember { mutableStateOf<AnalysisJobSnapshot?>(null) }
    var restoredSourceUri by remember { mutableStateOf<String?>(null) }
    var analysisProgress by remember { mutableFloatStateOf(0f) }
    var analysisStage by remember { mutableStateOf("Ready") }
    var analysisError by remember { mutableStateOf<String?>(null) }
    val practiceSource = selectedVideo?.scheme=="file" && selectedVideo?.path == java.io.File(context.filesDir,"practice/MANIFEST-Practice.mp4").path
    val step = if (firstRunBlocksApp) null else rawGuideStep
    val practiceResultsReady = practiceSource && inspection != null &&
        analysisSnapshot?.sourceUri == selectedVideo.toString() && analysisSnapshot?.modelId == PRACTICE_MODEL &&
        analysisSnapshot?.status == "completed" && transcription != null
    LaunchedEffect(step) {
        when (step) {
            "analyst.review", "analyst.shorts-scenes" -> resultTab="Overview"
            "analyst.subtitles-export" -> resultTab="Edit"
        }
    }
    LaunchedEffect(step, guideRevision, practiceResultsReady) {
        val page = practicePage(step, guide?.complete == true, practiceResultsReady)
        if (page != null) screen = Screen.valueOf(page.name)
    }
    LaunchedEffect(step,practiceSource,inspection,practiceResultsReady) {
        if (step == null) return@LaunchedEffect
        if (practiceSource && inspection != null) guide?.record("analyst.sample","sample-ready")
        if (practiceResultsReady) guide?.record("analyst.progress","analysis-completed")
    }

    fun clearEditorSession() {
        activeDraftKey = null
        undoEdits = emptyList()
        redoEdits = emptyList()
        genreText = ""
        keywordText = ""
        shortsStartText = "0"
        shortsEndText = "0"
        cropVertical = true
        editSaveStatus = "Auto-save on"
    }

    fun applyEditValue(key: String, value: String) {
        when {
            key == "story" -> {
                val (story, genres, keywords) = readEditStory(value)
                storySuggestions = story
                genreText = genres
                keywordText = keywords
            }
            key == "shorts" -> {
                val json = JSONObject(value)
                shortsStartText = json.optString("start", "0")
                shortsEndText = json.optString("end", "0")
                cropVertical = json.optBoolean("vertical", true)
            }
            key.startsWith("caption:") -> {
                val index = key.substringAfter(":").toIntOrNull()
                if (index != null && index in captionDrafts.indices) {
                    captionDrafts = captionDrafts.toMutableList().also { it[index] = readEditCaption(value) }
                }
            }
        }
    }

    fun persistEdits(explicit: Boolean = false) {
        val key = activeDraftKey ?: return
        try {
            val original = transcription?.segments.orEmpty()
            val changed = JSONArray()
            captionDrafts.forEachIndexed { index, segment ->
                if (original.getOrNull(index)?.let { AnalystCaptionDraft.from(it) } != segment)
                    changed.put(JSONObject().put("index", index).put("value", editCaptionJson(segment)))
            }
            val payload = JSONObject()
                .put("story", editStoryJson(storySuggestions, genreText, keywordText))
                .put("shorts", editShortsJson(shortsStartText, shortsEndText, cropVertical))
                .put("captions", changed)
                .put("undo", JSONArray(undoEdits.map { it.json() }))
                .put("redo", JSONArray(redoEdits.map { it.json() }))
            val editor = editorPrefs.edit().putString(key, payload.toString())
            if (explicit) {
                editSaveStatus = if (editor.commit()) "Saved on this device ✓" else "Save failed. Tap Save to retry."
            } else {
                editor.apply()
                editSaveStatus = "Auto-saved on this device"
            }
        } catch (_: Exception) {
            editSaveStatus = "Save failed. Tap Save to retry."
        }
    }

    fun recordEdit(key: String, before: String, after: String) {
        if (activeDraftKey == null || before == after) return
        val change = AnalystEditChange(key, before, after)
        applyEditValue(key, after)
        undoEdits = (undoEdits + change).takeLast(150)
        redoEdits = redoEdits.filterNot { it.section == change.section }
        persistEdits()
    }

    fun editSection(tab: String) = if (tab == "Subtitles") "Edit" else tab
    fun navigateEditHistory(redo: Boolean) {
        val section = editSection(resultTab)
        val source = if (redo) redoEdits else undoEdits
        val index = source.indexOfLast { it.section == section }
        if (index < 0) return
        val change = source[index]
        applyEditValue(change.key, if (redo) change.after else change.before)
        val remaining = source.toMutableList().also { it.removeAt(index) }
        if (redo) {
            redoEdits = remaining
            undoEdits = (undoEdits + change).takeLast(150)
        } else {
            undoEdits = remaining
            redoEdits = (redoEdits + change).takeLast(150)
        }
        persistEdits()
    }

    fun restoreEditor(snapshot: AnalysisJobSnapshot, email: String) {
        clearEditorSession()
        val key = editorProjectKey(email, snapshot)
        activeDraftKey = key
        storySuggestions = snapshot.story
        genreText = snapshot.story?.genres?.joinToString(", ").orEmpty()
        keywordText = snapshot.story?.keywords?.joinToString(", ").orEmpty()
        captionDrafts = snapshot.transcription?.segments.orEmpty().map { AnalystCaptionDraft.from(it) }
        shortsStartText = snapshot.shorts.firstOrNull()?.startMs?.toString() ?: "0"
        shortsEndText = snapshot.shorts.firstOrNull()?.endMs?.toString() ?: "0"
        val raw = editorPrefs.getString(key, null) ?: return
        runCatching {
            val data = JSONObject(raw)
            if (data.has("story")) applyEditValue("story", data.getString("story"))
            if (data.has("shorts")) applyEditValue("shorts", data.getString("shorts"))
            val captions = data.optJSONArray("captions") ?: JSONArray()
            val restored = captionDrafts.toMutableList()
            for (i in 0 until captions.length()) {
                val item = captions.getJSONObject(i)
                val index = item.getInt("index")
                if (index in restored.indices) restored[index] = readEditCaption(item.getString("value"))
            }
            captionDrafts = restored
            fun history(key: String): List<AnalystEditChange> {
                val array = data.optJSONArray(key) ?: JSONArray()
                return (0 until array.length()).map { AnalystEditChange.parse(array.getJSONObject(it)) }.takeLast(150)
            }
            undoEdits = history("undo")
            redoEdits = history("redo")
            editSaveStatus = "Saved edits restored ✓"
        }.onFailure {
            editSaveStatus = "Some saved edits could not be restored."
        }
    }

    val clipExporter = remember(context) { VideoClipExporter(context) }
    var pendingClip by remember { mutableStateOf<ClipExportRequest?>(null) }
    var clipExportProgress by remember { mutableFloatStateOf(0f) }
    var clipExportMessage by remember { mutableStateOf<String?>(null) }
    var clipExportError by remember { mutableStateOf<String?>(null) }
    var clipExportJob by remember { mutableStateOf<Job?>(null) }
    var savedClipUri by remember { mutableStateOf<Uri?>(null) }
    var savedClipName by remember { mutableStateOf("") }
    // Share the busy lock with clip export, but keep the full-video status separate.
    var pendingLandscapeSource by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingPortraitTarget by rememberSaveable { mutableStateOf(false) }
    var landscapeProgress by remember { mutableFloatStateOf(0f) }
    var landscapeMessage by remember { mutableStateOf<String?>(null) }
    var landscapeError by remember { mutableStateOf<String?>(null) }
    var landscapeSavedUri by remember { mutableStateOf<Uri?>(null) }
    var landscapeRunning by remember { mutableStateOf(false) }
    var pendingLandscapeDestination by rememberSaveable { mutableStateOf<String?>(null) }
    val landscapeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { destination ->
        if (destination == null) pendingLandscapeSource = null
        else pendingLandscapeDestination = destination.toString()
    }
    LaunchedEffect(pendingLandscapeDestination, authSession?.email) {
        if (authSession == null) return@LaunchedEffect
        val destination = pendingLandscapeDestination?.let(Uri::parse) ?: return@LaunchedEffect
        val requestedSource = pendingLandscapeSource?.let(Uri::parse)
        pendingLandscapeDestination = null
        pendingLandscapeSource = null
        if (requestedSource != null && destination != requestedSource &&
            authSession != null && clipExportJob?.isActive != true && analysisSnapshot?.isBusy != true &&
            AnalysisForegroundService.currentSnapshot(context)?.isBusy != true) {
            landscapeProgress = 0f
            landscapeError = null
            landscapeSavedUri = null
            val targetOrientation = if (pendingPortraitTarget) VideoOrientation.PORTRAIT else VideoOrientation.LANDSCAPE
            landscapeMessage = "Converting full video to ${targetOrientation.label}…"
            landscapeRunning = true
            clipExportJob = scope.launch {
                var output: java.io.File? = null
                var saved = false
                try {
                    // No audio model or analysis is needed; this reads the selected video directly.
                    output = clipExporter.exportConverted(requestedSource, targetOrientation, VideoFrameMode.FIT) { landscapeProgress = it }
                    landscapeMessage = "Saving and checking ${targetOrientation.label} MP4…"
                    clipExporter.copyTo(output, destination, requiredOrientation = targetOrientation)
                    output = null
                    landscapeSavedUri = destination
                    landscapeProgress = 1f
                    landscapeMessage = "Saved and checked: ${targetOrientation.width} × ${targetOrientation.height} ${targetOrientation.label} MP4. Original video unchanged."
                    saved = true
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    landscapeMessage = "Conversion cancelled. Your original video is unchanged."
                    throw cancelled
                } catch (failure: Exception) {
                    landscapeMessage = null
                    landscapeError = failure.message ?: "Could not convert or save the video."
                } finally {
                    output?.delete()
                    if (!saved) {
                        // CreateDocument returns a new file. Never remove the original source.
                        val removed = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                            runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, destination) }
                                .getOrDefault(false)
                        }
                        if (!removed) landscapeError = (landscapeError ?: "Conversion did not finish.") +
                            " Delete the incomplete destination file before retrying."
                    }
                    landscapeRunning = false
                    clipExportJob = null
                }
            }
        } else {
            landscapeError = "Could not begin conversion. Choose the source and save a new file again."
        }
    }

    var compressionPreset by rememberSaveable { mutableStateOf(VideoCompressionPreset.BALANCED) }
    var pendingCompressionSource by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCompressionDurationMs by rememberSaveable { mutableLongStateOf(0L) }
    var pendingCompressionPreset by remember { mutableStateOf(VideoCompressionPreset.BALANCED) }
    var pendingCompressionDestination by rememberSaveable { mutableStateOf<String?>(null) }
    var compressionRunning by remember { mutableStateOf(false) }
    var compressionProgress by remember { mutableFloatStateOf(0f) }
    var compressionMessage by remember { mutableStateOf<String?>(null) }
    var compressionError by remember { mutableStateOf<String?>(null) }
    var compressionResult by remember { mutableStateOf<String?>(null) }
    val compressionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { destination ->
        if (destination == null) pendingCompressionSource = null
        else pendingCompressionDestination = destination.toString()
    }
    LaunchedEffect(pendingCompressionDestination, authSession?.email) {
        if (authSession == null) return@LaunchedEffect
        val destination = pendingCompressionDestination?.let(Uri::parse) ?: return@LaunchedEffect
        val source = pendingCompressionSource?.let(Uri::parse)
        val duration = pendingCompressionDurationMs
        val preset = pendingCompressionPreset
        pendingCompressionDestination = null
        pendingCompressionSource = null
        if (source == null || duration <= 0L || clipExportJob?.isActive == true || analysisSnapshot?.isBusy == true) {
            compressionError = "Could not start compression. Select the video again and retry."
            return@LaunchedEffect
        }
        compressionRunning = true
        compressionProgress = 0f
        compressionError = null
        compressionResult = null
        compressionMessage = "Reading original file size…"
        clipExportJob = scope.launch {
            var output: java.io.File? = null
            var saved = false
            try {
                val originalBytes = withContext(Dispatchers.IO) {
                    val descriptorLength = runCatching { context.contentResolver.openAssetFileDescriptor(source, "r")?.use { it.length } ?: -1L }.getOrDefault(-1L)
                    if (descriptorLength > 0L) descriptorLength
                    else if (source.scheme == "file") java.io.File(source.path ?: "").length()
                    else -1L
                }
                if (originalBytes <= 0L) throw IOException("Android could not determine this file's size. Copy it to device storage and try again.")
                compressionMessage = "Re-encoding video on this device…"
                output = clipExporter.exportCompressed(source, originalBytes, duration, preset) { compressionProgress = it }
                val compressedBytes = output.length()
                compressionMessage = "Saving and checking compressed MP4…"
                clipExporter.copyTo(output, destination)
                output = null
                compressionProgress = 1f
                compressionResult = "Original: %.1f MB  →  Compressed: %.1f MB  •  %d%% smaller".format(
                    originalBytes / 1048576.0, compressedBytes / 1048576.0,
                    VideoCompressionSpec.savedPercent(originalBytes, compressedBytes)
                )
                compressionMessage = "Compressed copy saved. Your original video is unchanged."
                saved = true
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                compressionMessage = "Compression cancelled. Your original video is unchanged."
                throw cancelled
            } catch (failure: Exception) {
                compressionMessage = null
                compressionError = failure.message ?: "Could not compress this video."
            } finally {
                output?.delete()
                if (!saved) {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, destination) }
                    }
                }
                compressionRunning = false
                clipExportJob = null
            }
        }
    }

    val clipExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { destination ->
        val request = pendingClip
        pendingClip = null
        val source = selectedVideo
        if (destination != null && request != null && source != null && clipExportJob?.isActive != true && analysisSnapshot?.isBusy != true && !landscapeRunning) {
            clipExportProgress = 0f
            savedClipUri = null
            savedClipName = ""
            clipExportError = null
            clipExportMessage = "Preparing MP4 clip…"
            clipExportJob = scope.launch {
                var output: java.io.File? = null
                try {
                    output = clipExporter.export(source, request.startMs, request.endMs, request.cropVertical) { clipExportProgress = it }
                    clipExportMessage = "Saving and checking MP4…"
                    clipExporter.copyTo(output, destination)
                    output = null
                    clipExportProgress = 1f
                    savedClipUri = destination
                    if (practiceSource) guide?.record("analyst.shorts-scenes","short-exported")
                    savedClipName = request.fileName
                    clipExportMessage = "Saved and checked " + request.fileName + "."
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    clipExportMessage = "Clip export cancelled. Your original video is unchanged."
                    throw cancelled
                } catch (failure: Exception) {
                    clipExportError = failure.message ?: "The clip could not be exported."
                    clipExportMessage = null
                } finally {
                    output?.delete()
                    clipExportJob = null
                }
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        val segments = editedSegments
        if (uri != null && segments.isNotEmpty()) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri, "w")?.use { SubtitleFormatter.writeSrt(segments, it) }
                    ?: throw IOException("The subtitle file could not be created.")
            } }.onSuccess { modelMessage = "SRT subtitles exported successfully."; if (practiceSource) guide?.record("analyst.subtitles-export","result-exported") }
                .onFailure { modelError = it.message ?: "Subtitle export failed." }
        }
    }
    val vttExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/vtt")) { uri ->
        val segments = editedSegments
        if (uri != null && segments.isNotEmpty()) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri, "w")?.use { SubtitleFormatter.writeWebVtt(segments, it) }
                    ?: throw IOException("The subtitle file could not be created.")
            } }.onSuccess { modelMessage = "WebVTT subtitles exported successfully."; if (practiceSource) guide?.record("analyst.subtitles-export","result-exported") }
                .onFailure { modelError = it.message ?: "Subtitle export failed." }
        }
    }

    LaunchedEffect(Unit) {
        val savedAccess = authPrefs.getString("access", "").orEmpty()
        val savedRefresh = authPrefs.getString("refresh", "").orEmpty()
        val savedEmail = authPrefs.getString("email", "").orEmpty()
        if (savedAccess.isNotBlank()) {
            val restored = withContext(Dispatchers.IO) { runCatching { AnalystAuth.restore(savedAccess, savedRefresh, savedEmail) } }
            restored.onSuccess { session ->
                authSession = session
                authPrefs.edit().putString("access", session.accessToken).putString("refresh", session.refreshToken).putString("email", session.email).apply()
            }.onFailure {
                authPrefs.edit().clear().apply()
                authMessage = "Please sign in with your MANIFEST creator or administrator account."
            }
        }
        authChecking = false
    }

    LaunchedEffect(updateCheckNonce) {
        updateCheckRunning = true
        if (playStoreInstalled) {
            playUpdateManager.appUpdateInfo
                .addOnSuccessListener { info ->
                    playUpdateInfo = info
                    if (info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
                        analystUpdateVersion = "Google Play build " + info.availableVersionCode()
                        analystUpdateMandatory = info.updatePriority() >= 4
                        analystUpdateMessage = if (analystUpdateMandatory) "A critical Manifest Ai update is available from Google Play." else "A new Manifest Ai update is available from Google Play."
                    } else if (info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                        (context as? Activity)?.let { playUpdateManager.startUpdateFlowForResult(info, AppUpdateType.IMMEDIATE, it, 8412) }
                    } else {
                        analystUpdateVersion = null
                        analystUpdateMandatory = false
                        analystUpdateMessage = "Manifest Ai is up to date on Google Play."
                    }
                    updateCheckRunning = false
                }
                .addOnFailureListener { error ->
                    analystUpdateMessage = error.message ?: "Google Play could not check for updates."
                    updateCheckRunning = false
                }
            return@LaunchedEffect
        }
        val manifest = withContext(Dispatchers.IO) {
            runCatching {
                val connection = (java.net.URL("https://raw.githubusercontent.com/trademonarchcodes/oaflix-analyst/main/update.json").openConnection() as java.net.HttpURLConnection)
                connection.connectTimeout = 12000
                connection.readTimeout = 15000
                connection.setRequestProperty("Cache-Control", "no-cache")
                try {
                    if (connection.responseCode !in 200..299) throw IOException("Update service is unavailable.")
                    org.json.JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                } finally { connection.disconnect() }
            }.getOrNull()
        }
        if (manifest != null) {
            val versionCode = manifest.optInt("versionCode", -1)
            val apkUrl = manifest.optString("apkUrl", "")
            val version = manifest.optString("version", "New version")
            val parsed = Uri.parse(apkUrl)
            val prefs = context.getSharedPreferences("oaflix_analyst_update_alerts", android.content.Context.MODE_PRIVATE)
            val deferCount = prefs.getInt("defer_count", 0)
            val lastDeferredVersion = prefs.getString("last_deferred_version", "").orEmpty()
            if (versionCode <= BuildConfig.VERSION_CODE) {
                prefs.edit().putInt("defer_count", 0).putString("last_deferred_version", "").apply()
                analystUpdateVersion = null
                analystUpdateUrl = null
                analystUpdateMandatory = false
                analystUpdateMessage = "Manifest Ai is up to date."
            } else if (parsed.scheme == "https" && parsed.host == "github.com" && parsed.path.orEmpty().contains("/releases/download/")) {
                analystUpdateVersion = version
                analystUpdateUrl = apkUrl
                val forcedByDeferrals = AnalystUpdateDeferralPolicy.requiresMandatoryUpdate(deferCount, lastDeferredVersion, version)
                analystUpdateMandatory = manifest.optBoolean("mandatory", false) || forcedByDeferrals
                analystUpdateMessage = if (analystUpdateMandatory) "This update is required after repeated postponements or because it was marked mandatory. Download and install it to continue using Manifest Ai." else "A new version is available. You can update now or choose NOT NOW."
            } else {
                analystUpdateMessage = "The update manifest did not contain a trusted APK link."
            }
        } else {
            analystUpdateMessage = "Could not check for updates. Tap CHECK AGAIN to retry."
        }
        updateCheckRunning = false
    }

    LaunchedEffect(analystUpdateDownloadId) {
        val downloadId = analystUpdateDownloadId ?: return@LaunchedEffect
        val manager = context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
        while (analystUpdateReadyUri == null && analystUpdateDownloadId == downloadId) {
            val info = withContext(Dispatchers.IO) {
                manager.query(android.app.DownloadManager.Query().setFilterById(downloadId))?.use { cursor ->
                    if (cursor.moveToFirst()) Triple(
                        cursor.getInt(cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_STATUS)),
                        cursor.getLong(cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                        cursor.getLong(cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    ) else Triple(-1, 0L, -1L)
                } ?: Triple(-1, 0L, -1L)
            }
            analystUpdateDownloadedBytes = info.second
            analystUpdateTotalBytes = info.third
            analystUpdateProgress = if (info.third > 0L) (info.second.toFloat() / info.third.toFloat()).coerceIn(0f, 1f) else 0f
            when (info.first) {
                android.app.DownloadManager.STATUS_SUCCESSFUL -> {
                    analystUpdateProgress = 1f
                    analystUpdateReadyUri = manager.getUriForDownloadedFile(downloadId)
                    analystUpdateMessage = if (analystUpdateReadyUri != null) "Update downloaded. Tap INSTALL to open Android's installer." else "The update file could not be opened."
                    break
                }
                android.app.DownloadManager.STATUS_FAILED -> {
                    analystUpdateMessage = "The update download failed. Tap RETRY DOWNLOAD."
                    analystUpdateDownloadId = null
                    break
                }
            }
            delay(700)
        }
    }

    LaunchedEffect(modelManager) {
        installedModelIds = runCatching { modelManager.installedModels().map { it.spec.id }.toSet() }
            .getOrDefault(emptySet())
        if (selectedModelId !in installedModelIds) selectedModelId = installedModelIds.firstOrNull()
    }

    // Subtitle selection is declared before restoration reads the saved job snapshot.
    var importedSubtitleUri by rememberSaveable { mutableStateOf<String?>(null) }
    var importedSubtitleName by rememberSaveable { mutableStateOf<String?>(null) }
    var importIntoResults by remember { mutableStateOf(false) }

    // Restore the project once. Subsequent service polling must never overwrite editor changes.
    LaunchedEffect(context, authSession?.email) {
        val email = authSession?.email ?: return@LaunchedEffect
        fun applySnapshot(snapshot: AnalysisJobSnapshot) {
            val previous = analysisSnapshot
            analysisSnapshot = snapshot
            analysisProgress = snapshot.progress
            analysisStage = snapshot.stage
            analysisError = snapshot.error
            if (snapshot.sourceUri.isNotBlank() && restoredSourceUri != snapshot.sourceUri) {
                restoredSourceUri = snapshot.sourceUri
                selectedVideo = runCatching { Uri.parse(snapshot.sourceUri) }.getOrNull()
                selectedName = snapshot.sourceName
                if (snapshot.modelId.isNotBlank() && snapshot.modelId != "subtitle-import") selectedModelId = snapshot.modelId
                importedSubtitleUri = snapshot.subtitleUri
                importedSubtitleName = snapshot.subtitleUri?.substringAfterLast('/')?.take(48)
                inspection = null
                inspectionError = null
            }
            if (snapshot.status == "cancelled") {
                transcription = null
                captionDrafts = emptyList()
                sceneAnalysis = null
                shortsCandidates = emptyList()
                visualLabels = emptyList()
                storySuggestions = null
                clearEditorSession()
                return
            }
            if (snapshot.status == "completed" && previous != null && previous.status == "completed" &&
                previous.sourceUri == snapshot.sourceUri && previous.modelId == snapshot.modelId && activeDraftKey != null) return
            snapshot.transcription?.let { transcription = it }
            snapshot.scenes?.let { sceneAnalysis = it }
            shortsCandidates = snapshot.shorts
            visualLabels = snapshot.visualLabels
            if (snapshot.status == "completed") {
                restoreEditor(snapshot, email)
            } else if (activeDraftKey == null) {
                captionDrafts = snapshot.transcription?.segments.orEmpty().map { AnalystCaptionDraft.from(it) }
                storySuggestions = snapshot.story
            }
        }
        val initial = AnalysisForegroundService.currentSnapshot(context)
        if (initial != null) {
            applySnapshot(initial)
            if (guide?.current == null) {
                if (initial.isBusy || initial.status == "cancelled") screen = Screen.ANALYSIS
                else if (initial.status == "completed") screen = Screen.RESULTS
            }
        } else if (selectedVideo == null && selectionPrefs.getString("owner", null) == email) {
            val savedUri = selectionPrefs.getString("uri", null)
            if (!savedUri.isNullOrBlank()) {
                selectedVideo = Uri.parse(savedUri)
                selectedName = selectionPrefs.getString("name", "Selected video") ?: "Selected video"
                restoredSourceUri = savedUri
                screen = Screen.ANALYSIS
            }
        }
        while (true) {
            delay(700)
            AnalysisForegroundService.currentSnapshot(context)?.let { snapshot ->
                if (snapshot.isBusy || snapshot.status == "completed" ||
                    snapshot.status == "failed" || snapshot.status == "cancelled") {
                    val wasCompleted = analysisSnapshot?.status == "completed"
                    applySnapshot(snapshot)
                    if (snapshot.status == "completed" && !wasCompleted && guide?.current == null) screen = Screen.RESULTS
                }
            }
        }
    }

    // Reading container metadata is the only work triggered by selection. A new
    // URI cancels the old effect; the mutex also prevents overlapping native
    // metadata reads if the old provider is slow to return.
    var inspectionAttempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(selectedVideo, authSession?.email, inspectionAttempt) {
        val uri = selectedVideo ?: return@LaunchedEffect
        if (authSession == null) return@LaunchedEffect
        inspection = null
        inspectionError = null
        val inspected = inspectionMutex.withLock {
            withContext(Dispatchers.IO) {
                try {
                    Result.success(VideoInspector.inspect(context, uri))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Result.failure(failure)
                }
            }
        }
        if (selectedVideo == uri) {
            inspected.onSuccess { inspection = it }
                .onFailure {
                    inspectionError = "Could not read video details. Retry or select another local video. " +
                        (it.message ?: "")
                }
        }
    }

    // Android may recreate the Activity while DocumentsUI is in front. Hold
    // its result until account restoration completes instead of dropping it.
    var pendingVideoUri by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDurableGrant by rememberSaveable { mutableStateOf(false) }
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            importedSubtitleUri = uri.toString()
            importedSubtitleName = uri.lastPathSegment?.substringAfterLast('/') ?: "Subtitle file"
            if (importIntoResults) {
                importIntoResults = false
                runCatching {
                    val imported = ImportedSubtitleReader.read(context, uri, inspection?.durationMs ?: 0L)
                    transcription = imported
                    captionDrafts = imported.segments.map { AnalystCaptionDraft.from(it) }
                    undoEdits = emptyList()
                    redoEdits = emptyList()
                    editSaveStatus = "Imported \${imported.segments.size} subtitle cues. Review and save your edits."
                    resultTab = "Subtitles"
                    screen = Screen.RESULTS
                }.onFailure { modelError = it.message ?: "The subtitle file could not be imported." }
            } else {
                selectionMessage = "Subtitle file selected. Speech recognition model download can be skipped for this video."
            }
        }
    }
    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingDurableGrant = runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.isSuccess
            pendingVideoUri = uri.toString()
        }
    }
    LaunchedEffect(pendingVideoUri, authSession?.email) {
        val email = authSession?.email ?: return@LaunchedEffect
        val uri = pendingVideoUri?.let(Uri::parse) ?: return@LaunchedEffect
        val durableGrant = pendingDurableGrant
        pendingVideoUri = null
        if (analysisSnapshot?.isBusy == true || clipExportJob?.isActive == true || landscapeRunning || pendingLandscapeSource != null || compressionRunning || pendingCompressionSource != null) {
            selectionMessage = "Finish or cancel the current operation before selecting another video."
            screen = Screen.ANALYSIS
            return@LaunchedEffect
        }
        persistEdits()
        val cleared = runCatching { AnalysisForegroundService.clearPrevious(context) }
        if (cleared.isFailure) {
            selectionMessage = "Could not clear the previous analysis. Please try selecting again."
            screen = Screen.ANALYSIS
        } else {
            clearEditorSession()
            analysisSnapshot = null
            restoredSourceUri = uri.toString()
            selectedVideo = uri
            landscapeSavedUri = null
            landscapeMessage = null
            landscapeError = null
            landscapeProgress = 0f
            selectedName = uri.lastPathSegment?.substringAfterLast('/')?.take(48) ?: "Selected video"
            // Store only the selected URI and label, before any native media work.
            val prefs = selectionPrefs.edit().clear()
            if (durableGrant) prefs.putString("owner", email).putString("uri", uri.toString()).putString("name", selectedName)
            prefs.apply()
            selectionMessage = if (durableGrant) null else "This file provider grants temporary access. Reselect the video if access expires."
            inspection = null
            inspectionError = null
            inspectionAttempt++
            transcription = null
            captionDrafts = emptyList()
            sceneAnalysis = null
            shortsCandidates = emptyList()
            visualLabels = emptyList()
            storySuggestions = null
            analysisProgress = 0f
            analysisStage = "Ready"
            analysisError = null
            screen = Screen.ANALYSIS
        }
    }

    var confirmPracticeReplacement by remember { mutableStateOf(false) }
    fun choosePracticeVideo(confirmed: Boolean = false) {
        if (analysisSnapshot?.isBusy == true || clipExportJob?.isActive == true || landscapeRunning || pendingLandscapeSource != null || compressionRunning || pendingCompressionSource != null) {
            selectionMessage = "Finish or cancel the current operation before loading the practice video."
            return
        }
        if (selectedVideo != null && !practiceSource && !confirmed) {
            confirmPracticeReplacement = true
            return
        }
        runCatching {
            val dir = java.io.File(context.filesDir, "practice").apply { mkdirs() }
            val file = java.io.File(dir, "MANIFEST-Practice.mp4")
            context.assets.open("oaflix-practice.mp4").use { input -> file.outputStream().use { output -> input.copyTo(output) } }
            pendingDurableGrant = true // The file is in this app's own storage.
            pendingVideoUri = Uri.fromFile(file).toString()
        }.onFailure { selectionMessage = "Could not load the sample video. Please try again."; screen = Screen.ANALYSIS }
    }

    fun chooseVideo() {
        if (analysisSnapshot?.isBusy == true || clipExportJob?.isActive == true || landscapeRunning || pendingLandscapeSource != null || compressionRunning || pendingCompressionSource != null) {
            selectionMessage = "Finish or cancel the current operation before selecting another video."
            screen = Screen.ANALYSIS
            return
        }
        runCatching { videoPicker.launch(arrayOf("video/*")) }.onFailure {
            selectionMessage = "Android could not open the video picker. Please try again."
            screen = Screen.ANALYSIS
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Blue,
            secondary = BlueBright,
            background = Night,
            surface = Panel,
            onBackground = White,
            onSurface = White
        )
    ) {
        CompositionLocalProvider(LocalWalkthrough provides guideUi) {
        if (confirmPracticeReplacement) {
            androidx.compose.material3.AlertDialog(onDismissRequest={confirmPracticeReplacement=false},
                title={Text("Switch to practice video?")},
                text={Text("Save or export your current results first. This switches the temporary analysis workspace to the bundled sample; the original video and existing exported files are not changed.")},
                confirmButton={androidx.compose.material3.TextButton(onClick={confirmPracticeReplacement=false;choosePracticeVideo(true)}){Text("Switch to sample")}},
                dismissButton={androidx.compose.material3.TextButton(onClick={confirmPracticeReplacement=false}){Text("Cancel")}})
        }
        if (authChecking) {
            Box(Modifier.fillMaxSize().background(Night), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    CircularProgressIndicator(color = BlueBright)
                    Text("VERIFYING MANIFEST ACCOUNT", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else if (authSession == null) {
            AnalystLoginScreen(message = authMessage, busy = authBusy, onSignIn = { email, password ->
                if (!authBusy) {
                    authBusy = true
                    authMessage = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { AnalystAuth.signIn(email.trim(), password) } }
                        result.onSuccess { session ->
                            restoredFirstRunSession = false
                            authSession = session
                            authPrefs.edit().putString("access", session.accessToken).putString("refresh", session.refreshToken).putString("email", session.email).apply()
                        }.onFailure { authMessage = it.message ?: "Unable to sign in. Please try again." }
                        authBusy = false
                    }
                }
            })
        } else if (firstRunBlocksApp) {
            Box(Modifier.fillMaxSize().background(Color.Black))
        } else {
        Scaffold(
            containerColor = Night,
            bottomBar = {
                Row(
                    Modifier.fillMaxWidth().background(Color(0xFF0A111D)).padding(horizontal = 4.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NavItem("⌂", "Home", screen == Screen.HOME) { screen = Screen.HOME }
                    NavItem("◉", "Analysis", screen == Screen.ANALYSIS) { screen = Screen.ANALYSIS }
                    NavItem("▤", "Results", screen == Screen.RESULTS) { screen = Screen.RESULTS }
                    NavItem("▶", "Shorts", screen == Screen.SHORTS) { screen = Screen.SHORTS }
                    NavItem("⚙", "Settings", screen == Screen.SETTINGS) { screen = Screen.SETTINGS }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (screen) {
                    Screen.HOME -> HomeScreen(
                        selectedName = if (selectedVideo == null) null else selectedName,
                        selectedModelName = modelManager.availableModels.firstOrNull { it.id == selectedModelId }?.displayName,
                        onChooseVideo = { chooseVideo() },
                        onChoosePracticeVideo = { choosePracticeVideo() },
                        onOpenAnalysis = { screen = Screen.ANALYSIS; guide?.record("analyst.dashboard","workspace-opened") },
                        onOpenResults = { screen = Screen.RESULTS },
                        onOpenModels = { screen = Screen.MODELS }
                    )
                    Screen.SHORTS -> ShortsWorkspaceScreen(
                        selectedVideoName = if (selectedVideo == null) null else selectedName,
                        analysisRunning = analysisSnapshot?.isBusy == true,
                        canGenerateMetadata = transcription != null,
                        onChooseVideo = { chooseVideo() },
                        onOpenAnalysis = { screen = Screen.ANALYSIS },
                        onOpenResults = { screen = Screen.RESULTS; resultTab = "Overview" },
                        onGenerateMetadata = {
                            val session = authSession ?: throw IllegalStateException("Sign in to Manifest Ai first.")
                            val transcript = transcription ?: throw IllegalStateException("Analyse the selected Short first so Analyst can use its transcript.")
                            OpenRouterStoryClient.generateShortsMetadata(session.accessToken, transcript, visualLabels, selectedName)
                        }
                    )
                    Screen.ANALYSIS -> AnalysisScreen(
                        selectedName = selectedName,
                        videoUri = selectedVideo,
                        hasVideo = selectedVideo != null,
                        inspection = inspection,
                        inspectionError = inspectionError,
                        selectionMessage = selectionMessage,
                        isExportingVideo = clipExportJob?.isActive == true || landscapeRunning || compressionRunning,
                        isConvertingLandscape = landscapeRunning,
                        landscapeProgress = landscapeProgress,
                        landscapeMessage = landscapeMessage,
                        landscapeError = landscapeError,
                        landscapeSavedUri = landscapeSavedUri,
                        isCompressingVideo = compressionRunning,
                        compressionProgress = compressionProgress,
                        compressionMessage = compressionMessage,
                        compressionError = compressionError,
                        compressionResult = compressionResult,
                        compressionPreset = compressionPreset,
                        onSelectCompressionPreset = { compressionPreset = it },
                        onCompressVideo = {
                            val source = selectedVideo
                            val duration = inspection?.durationMs
                            if (source != null && duration != null && !compressionRunning &&
                                clipExportJob?.isActive != true && !landscapeRunning && analysisSnapshot?.isBusy != true) {
                                pendingCompressionSource = source.toString()
                                pendingCompressionDurationMs = duration
                                pendingCompressionPreset = compressionPreset
                                val name = selectedName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_")
                                    .take(60).ifBlank { "MANIFEST-video" }
                                runCatching { compressionLauncher.launch(name + "-compressed.mp4") }.onFailure {
                                    pendingCompressionSource = null
                                    compressionError = "Android could not open the save dialog. Try again."
                                }
                            }
                        },
                        onCancelCompression = { if (compressionRunning) clipExportJob?.cancel() },
                        onConvertLandscape = {
                            pendingPortraitTarget = false
                            val source = selectedVideo
                            if (source != null && inspection != null && analysisSnapshot?.isBusy != true &&
                                clipExportJob?.isActive != true && !landscapeRunning && !compressionRunning && pendingLandscapeSource == null && pendingCompressionSource == null) {
                                pendingLandscapeSource = source.toString()
                                val name = selectedName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_")
                                    .take(60).ifBlank { "MANIFEST-video" }
                                runCatching { landscapeLauncher.launch(name + "-landscape-16x9.mp4") }.onFailure {
                                    pendingLandscapeSource = null
                                    landscapeError = "Android could not open the save dialog. Try again."
                                }
                            }
                        },
                        onConvertPortrait = {
                            pendingPortraitTarget = true
                            val source = selectedVideo
                            if (source != null && inspection != null && analysisSnapshot?.isBusy != true &&
                                clipExportJob?.isActive != true && !landscapeRunning && !compressionRunning && pendingLandscapeSource == null && pendingCompressionSource == null) {
                                pendingLandscapeSource = source.toString()
                                val name = selectedName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_").take(60).ifBlank { "MANIFEST-video" }
                                runCatching { landscapeLauncher.launch(name + "-portrait-9x16.mp4") }.onFailure {
                                    pendingLandscapeSource = null
                                    landscapeError = "Android could not open the save dialog. Try again."
                                }
                            }
                        },
                        onCancelLandscape = { if (landscapeRunning) clipExportJob?.cancel() },
                        onOpenLandscape = {
                            landscapeSavedUri?.let { uri ->
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                }.onFailure {
                                    landscapeError = "The MP4 is saved. Open it in your Files app."
                                }
                            }
                        },
                        onRetryInspection = { inspectionAttempt++ },
                        onChooseVideo = { chooseVideo() },
                        onChoosePracticeVideo = { choosePracticeVideo() },
                        practiceSource = practiceSource,
                        practiceResultsReady = practiceResultsReady,
                        onOpenResults = { screen = Screen.RESULTS; if (practiceResultsReady) guide?.record("analyst.review","review-opened") },
                        selectedModelName = modelManager.availableModels.firstOrNull { it.id == selectedModelId }?.displayName,
                        isModelInstalled = (practiceSource && guide?.current != null) || selectedModelId?.let { it in installedModelIds } == true,
                        isRunning = analysisSnapshot?.isBusy == true,
                        isCancelling = analysisSnapshot?.status == "cancelling",
                        isCompleted = analysisSnapshot?.status == "completed",
                        progress = analysisProgress,
                        stage = analysisStage,
                        timing = analysisSnapshot?.timing,
                        error = analysisError,
                        hasTranscript = transcription != null,
                        importedSubtitleName = importedSubtitleName,
                        onChooseSubtitles = { subtitlePicker.launch(arrayOf("application/x-subrip", "text/vtt", "text/plain", "*/*")) },
                        sceneAnalysis = sceneAnalysis,
                        shortsCandidates = shortsCandidates,
                        onStartAnalysis = {
                            val source = selectedVideo
                            val modelId = when {
                                practiceSource && guide?.current != null -> PRACTICE_MODEL
                                !importedSubtitleUri.isNullOrBlank() -> "subtitle-import"
                                else -> selectedModelId
                            }
                            val duration = inspection?.durationMs
                            if (source != null && modelId != null && duration != null &&
                                analysisSnapshot?.isBusy != true && clipExportJob?.isActive != true && !landscapeRunning && !compressionRunning) {
                                persistEdits()
                                clearEditorSession()
                                analysisError = null
                                analysisProgress = 0f
                                analysisStage = "Starting analysis"
                                val initial = AnalysisJobSnapshot(
                                    status = "running", sourceUri = source.toString(),
                                    sourceName = selectedName, durationMs = duration,
                                    modelId = modelId, subtitleUri = importedSubtitleUri, stage = "Starting analysis", progress = 0f
                                )
                                runCatching {
                                    AnalysisForegroundService.start(context, initial)
                                }.onSuccess { snapshot ->
                                    analysisSnapshot = snapshot
                                    if (practiceSource) guide?.record("analyst.analyze","analysis-started")
                                    analysisStage = snapshot.stage
                                    analysisProgress = snapshot.progress
                                    analysisError = snapshot.error
                                }.onFailure {
                                    analysisSnapshot = initial.copy(status = "failed", error = it.message ?: "Could not start background analysis.")
                                    analysisError = it.message ?: "Could not start background analysis."
                                }
                            } else if (duration == null) {
                                analysisError = "Video details are still loading. Please try again."
                            }
                        },
                        onCancelAnalysis = {
                            runCatching { AnalysisForegroundService.cancel(context) }
                                .onSuccess { snapshot ->
                                    if (snapshot != null) {
                                        analysisSnapshot = snapshot
                                        analysisStage = snapshot.stage
                                        analysisProgress = snapshot.progress
                                        analysisError = snapshot.error
                                    }
                                }
                                .onFailure { analysisError = it.message ?: "Could not request cancellation. Please try again." }
                        },
                        onOpenModels = { screen = Screen.MODELS }
                    )
                    Screen.RESULTS -> ResultsScreen(
                        tab = resultTab,
                        onTab = { persistEdits(); resultTab = it; if (practiceSource && it=="Scenes") guide?.record("analyst.shorts-scenes","scenes-opened") },
                        hasVideo = selectedVideo != null,
                        selectedName = selectedName,
                        videoUri = selectedVideo,
                        durationMs = inspection?.durationMs,
                        finalAnalysisElapsedMs = analysisSnapshot?.takeIf { it.status == "completed" }
                            ?.timing?.let { it.totalElapsedMs(SystemClock.elapsedRealtime()) },
                        clipExportProgress = clipExportProgress,
                        clipExportMessage = clipExportMessage,
                        clipExportError = clipExportError,
                        savedClipUri = savedClipUri,
                        savedClipName = savedClipName,
                        isExportingClip = clipExportJob?.isActive == true && !landscapeRunning,
                        clipExportBlocked = analysisSnapshot?.isBusy == true || landscapeRunning,
                        onExportClip = { start, end, name, vertical ->
                            val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(60).ifBlank { "MANIFEST-clip" } + ".mp4"
                            if (analysisSnapshot?.isBusy != true && clipExportJob?.isActive != true && !landscapeRunning && !compressionRunning) {
                                pendingClip = ClipExportRequest(start, end, safeName, vertical)
                                clipExportLauncher.launch(safeName)
                            }
                        },
                        transcription = transcription,
                        sceneAnalysis = sceneAnalysis,
                        trailerAccessToken = authSession?.accessToken,
                        visualLabels = visualLabels,
                        storySuggestions = storySuggestions,
                        genreText = genreText,
                        keywordText = keywordText,
                        onGenreTextChange = { raw ->
                            storySuggestions?.let { story ->
                                recordEdit("story", editStoryJson(story, genreText, keywordText), editStoryJson(story, raw, keywordText))
                            }
                        },
                        onKeywordTextChange = { raw ->
                            storySuggestions?.let { story ->
                                recordEdit("story", editStoryJson(story, genreText, keywordText), editStoryJson(story, genreText, raw))
                            }
                        },
                        aiGenerating = aiGenerating,
                        aiError = aiError,
                        onGenerateAi = {
                            val session = authSession
                            val transcript = transcription
                            if (session == null || transcript == null) {
                                aiError = "Sign in and complete speech analysis before generating an AI synopsis."
                            } else if (!aiGenerating) {
                                aiGenerating = true
                                aiError = null
                                val generatingFor = activeDraftKey
                                scope.launch {
                                    try {
                                        val draft = OpenRouterStoryClient.generate(
                                            session.accessToken,
                                            transcript,
                                            visualLabels,
                                            sceneAnalysis?.changes.orEmpty(),
                                            selectedName
                                        )
                                        val base = storySuggestions ?: StorySuggestionEngine.suggest(transcript, visualLabels)
                                        val updated = base.copy(
                                            synopsis = draft.synopsis,
                                            shortDescription = draft.shortDescription,
                                            extendedDescription = draft.extendedDescription,
                                            genres = draft.genres,
                                            keywords = draft.keywords
                                        )
                                        if (generatingFor != null && generatingFor == activeDraftKey) {
                                            recordEdit("story", editStoryJson(storySuggestions, genreText, keywordText),
                                                editStoryJson(updated, updated.genres.joinToString(", "), updated.keywords.joinToString(", ")))
                                        }
                                        aiError = "AI draft generated (confidence: ${draft.confidence}). Review every detail before publishing."
                                    } catch (failure: Exception) {
                                        aiError = failure.message ?: "AI metadata could not be generated. Your local analysis is unchanged."
                                    } finally {
                                        aiGenerating = false
                                    }
                                }
                            }
                        },
                        onStoryDraftChange = { updated ->
                            recordEdit("story", editStoryJson(storySuggestions, genreText, keywordText), editStoryJson(updated, genreText, keywordText))
                        },
                        shortsCandidates = shortsCandidates,
                        shortsStartText = shortsStartText,
                        shortsEndText = shortsEndText,
                        cropVertical = cropVertical,
                        onShortsChange = { start, end, crop ->
                            recordEdit("shorts", editShortsJson(shortsStartText, shortsEndText, cropVertical), editShortsJson(start, end, crop))
                        },
                        editedSegments = editedSegments,
                        captionDrafts = captionDrafts,
                        onEditSegment = { index, segment ->
                            captionDrafts.getOrNull(index)?.let { before ->
                                recordEdit("caption:$index", editCaptionJson(before), editCaptionJson(segment))
                            }
                        },
                        canSaveEdits = activeDraftKey != null,
                        canUndo = undoEdits.any { it.section == editSection(resultTab) },
                        canRedo = redoEdits.any { it.section == editSection(resultTab) },
                        editSaveStatus = editSaveStatus,
                        onUndo = { navigateEditHistory(false) },
                        onRedo = { navigateEditHistory(true) },
                        onSave = { persistEdits(explicit = true) },
                        onChooseVideo = { chooseVideo() },
                        onImportSubtitles = { importIntoResults = true; subtitlePicker.launch(arrayOf("application/x-subrip", "text/vtt", "text/plain", "*/*")) },
                        onExportSrt = {
                            if (captionDrafts.any { it.text.isNotBlank() && it.validSegment() == null }) editSaveStatus = "Fix invalid caption timestamps before exporting."
                            else if (editedSegments.isEmpty()) editSaveStatus = "There are no non-empty captions to export."
                            else { persistEdits(); exportLauncher.launch(selectedName.substringBeforeLast('.', selectedName) + ".srt") }
                        },
                        onExportVtt = {
                            if (captionDrafts.any { it.text.isNotBlank() && it.validSegment() == null }) editSaveStatus = "Fix invalid caption timestamps before exporting."
                            else if (editedSegments.isEmpty()) editSaveStatus = "There are no non-empty captions to export."
                            else { persistEdits(); vttExportLauncher.launch(selectedName.substringBeforeLast('.', selectedName) + ".vtt") }
                        }
                    )
                    Screen.SETTINGS -> AnalystSettingsScreen(
                        updateVersion = analystUpdateVersion,
                        updateMessage = analystUpdateMessage,
                        updateMandatory = analystUpdateMandatory,
                        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
                        analysisRunning = analysisSnapshot?.isBusy == true,
                        updateProgress = analystUpdateProgress,
                        updateCheckRunning = updateCheckRunning,
                        updateDownloadActive = analystUpdateDownloadId != null,
                        updateReady = analystUpdateReadyUri != null,
                        onCheckUpdates = { updateCheckNonce++; analystUpdateMessage = "Checking for updates…" },
                        onDownloadUpdate = {
                            if (playStoreInstalled) {
                                val info = playUpdateInfo
                                val activity = context as? Activity
                                if (info != null && activity != null && info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
                                    playUpdateManager.startUpdateFlowForResult(info, AppUpdateType.IMMEDIATE, activity, 8412)
                                } else { updateCheckNonce++; analystUpdateMessage = "Checking Google Play for an available update…" }
                            } else {
                            val url = analystUpdateUrl
                            if (!url.isNullOrBlank() && analystUpdateDownloadId == null) {
                                analystUpdateProgress = 0f
                                analystUpdateReadyUri = null
                                val request = android.app.DownloadManager.Request(Uri.parse(url))
                                    .setTitle("Manifest Ai update")
                                    .setDescription("Downloading version " + (analystUpdateVersion ?: "latest"))
                                    .setMimeType("application/vnd.android.package-archive")
                                    .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                    .setAllowedOverMetered(true).setAllowedOverRoaming(false)
                                    .setDestinationInExternalFilesDir(context, android.os.Environment.DIRECTORY_DOWNLOADS, "MANIFEST-Analyst-update.apk")
                                val manager = context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
                                analystUpdateDownloadId = manager.enqueue(request)
                                analystUpdateMessage = "Downloading update…"
                            }
                            }
                        },
                        onInstallUpdate = {
                            if (playStoreInstalled) {
                                val info = playUpdateInfo
                                (context as? Activity)?.let { activity -> if (info != null) playUpdateManager.startUpdateFlowForResult(info, AppUpdateType.IMMEDIATE, activity, 8412) }
                            } else {
                            val readyUri = analystUpdateReadyUri
                            if (readyUri != null) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    analystUpdateMessage = "Allow Analyst to install updates, return here, then tap INSTALL."
                                } else {
                                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(readyUri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                }
                            }
                            }
                        },
                        signedInEmail = authSession?.email.orEmpty(),
                        signedInRole = authSession?.role.orEmpty(),
                        onSignOut = {
                            clipExportJob?.cancel()
                            pendingLandscapeSource = null
                            pendingLandscapeDestination = null
                            landscapeSavedUri = null
                            landscapeMessage = null
                            landscapeError = null
                            persistEdits(explicit = true)
                            clearEditorSession()
                            analysisSnapshot = null
                            transcription = null
                            captionDrafts = emptyList()
                            storySuggestions = null
                            restoredSourceUri = null
                            selectedVideo = null
                            selectedName = "No video selected"
                            inspection = null
                            inspectionError = null
                            selectionMessage = null
                            pendingVideoUri = null
                            pendingDurableGrant = false
                            selectionPrefs.edit().clear().apply()
                            authPrefs.edit().clear().apply()
                            authSession = null
                            screen = Screen.HOME
                        },
                        onBack = { screen = Screen.HOME },
                        onNotifications = { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
                        onOpenModels = { screen = Screen.MODELS },
                        onOpenHelpFeature = { destination -> screen = Screen.valueOf(destination) }
                    )
                    Screen.MODELS -> ModelLibraryScreen(
                        models = modelManager.availableModels,
                        installedIds = installedModelIds,
                        activeDownloadId = activeDownloadId,
                        progress = downloadProgress,
                        error = modelError,
                        message = modelMessage,
                        selectedModelId = selectedModelId,
                        onSelectModel = { selectedModelId = it; modelMessage = "Selected model for the next analysis." },
                        onBack = { screen = Screen.HOME },
                        onDownload = { modelId ->
                            if (downloadJob?.isActive != true) {
                                modelError = null
                                modelMessage = null
                                activeDownloadId = modelId
                                downloadProgress = 0f
                                downloadJob = scope.launch {
                                    var lastProgress: WhisperModelManager.DownloadProgress? = null
                                    val modelName = modelManager.availableModels.firstOrNull { it.id == modelId }?.displayName ?: "Whisper model"
                                    try {
                                        postModelDownloadNotification(context, modelName, 0L, 0L, stage = "Preparing download")
                                        val installed = modelManager.download(modelId) { update ->
                                            lastProgress = update
                                            postModelDownloadNotification(context, modelName, update.downloadedBytes, update.totalBytes)
                                            scope.launch { downloadProgress = update.fraction }
                                        }
                                        installedModelIds = modelManager.installedModels().map { it.spec.id }.toSet()
                                        if (selectedModelId == null || selectedModelId !in installedModelIds) selectedModelId = installed.spec.id
                                        modelMessage = installed.spec.displayName + " is ready for offline use."
                                        postModelDownloadNotification(context, modelName, installed.sizeBytes, installed.sizeBytes, completed = true)
                                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                        modelMessage = "Download paused. Tap Download to resume."
                                        lastProgress?.let { postModelDownloadNotification(context, modelName, it.downloadedBytes, it.totalBytes, stage = "Paused", ongoing = false) }
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        modelError = failure.message ?: "The model could not be downloaded."
                                        lastProgress?.let { postModelDownloadNotification(context, modelName, it.downloadedBytes, it.totalBytes, stage = "Download failed", ongoing = false) }
                                    } finally {
                                        activeDownloadId = null
                                        downloadJob = null
                                    }
                                }
                            }
                        },
                        onCancel = { downloadJob?.cancel() },
                        onDelete = { modelId ->
                            if (modelManager.deleteModel(modelId)) {
                                if (selectedModelId == modelId) selectedModelId = null
                                installedModelIds = modelManager.installedModels().map { it.spec.id }.toSet()
                                modelMessage = "Model removed from this device."
                            } else {
                                modelError = "The model could not be removed."
                            }
                        }
                    )
                }
            }
        }
        if (analystUpdateVersion != null) {
            AlertDialog(
                onDismissRequest = { if (!analystUpdateMandatory && analystUpdateDownloadId == null) deferAnalystUpdate() },
                title = { Text(if (analystUpdateMandatory) "Manifest Ai update required" else "Manifest Ai update available", fontWeight = FontWeight.ExtraBold) },
                text = { Text(analystUpdateMessage + "\n\nInstalled version: ${BuildConfig.VERSION_NAME}\nAvailable version: $analystUpdateVersion", color = Muted, lineHeight = 20.sp) },
                confirmButton = {
                    TextButton(onClick = {
                        if (playStoreInstalled) {
                            val info = playUpdateInfo
                            (context as? Activity)?.let { activity ->
                                if (info != null && info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE) {
                                    playUpdateManager.startUpdateFlowForResult(info, AppUpdateType.IMMEDIATE, activity, 8412)
                                } else { updateCheckNonce++; analystUpdateMessage = "Checking Google Play for an update…" }
                            }
                        } else {
                        val readyUri = analystUpdateReadyUri
                        if (readyUri != null) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}" )).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                analystUpdateMessage = "Allow Manifest Ai to install updates, return here, then tap INSTALL again."
                            } else {
                                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(readyUri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            }
                        } else if (analystUpdateDownloadId == null) {
                            val url = analystUpdateUrl
                            if (!url.isNullOrBlank()) {
                                val request = android.app.DownloadManager.Request(Uri.parse(url))
                                    .setTitle("Manifest Ai update")
                                    .setDescription("Downloading version $analystUpdateVersion")
                                    .setMimeType("application/vnd.android.package-archive")
                                    .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                    .setAllowedOverMetered(true).setAllowedOverRoaming(false)
                                    .setDestinationInExternalFilesDir(context, android.os.Environment.DIRECTORY_DOWNLOADS, "MANIFEST-Analyst-update.apk")
                                val manager = context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
                                analystUpdateDownloadId = manager.enqueue(request)
                                analystUpdateMessage = "Downloading update. Android will show download progress in notifications."
                            }
                        }
                        }
                    }) { Text(if (analystUpdateReadyUri != null) "INSTALL" else if (analystUpdateDownloadId != null) "DOWNLOADING…" else "DOWNLOAD UPDATE", color = BlueBright, fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    if (!analystUpdateMandatory && analystUpdateDownloadId == null) TextButton(onClick = { deferAnalystUpdate() }) { Text("NOT NOW") }
                }
            )
        }

        }
    }
    } // walkthrough context
}
@Composable
private fun AnalystLoginScreen(message: String?, busy: Boolean, onSignIn: (String, String) -> Unit) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF090D18), Color(0xFF070B14), Color.Black))
        ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.fillMaxWidth().height(340.dp).align(Alignment.TopCenter)
                .background(Brush.radialGradient(listOf(Color(0x33258CFF), Color.Transparent)))
        )
        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = 470.dp)
                .padding(horizontal = 24.dp, vertical = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(id = R.drawable.manifest_wordmark),
                contentDescription = "MANIFEST",
                modifier = Modifier.width(230.dp).height(48.dp),
                contentScale = ContentScale.Fit
            )
            Text(
                "AI  /  ANALYST",
                color = BlueBright,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
            Spacer(Modifier.height(30.dp))
            Column(
                Modifier.fillMaxWidth()
                    .border(BorderStroke(1.dp, Color(0xFF263C57)), RoundedCornerShape(24.dp))
                    .background(Color(0xF0101724), RoundedCornerShape(24.dp))
                    .padding(23.dp)
            ) {
                Text("SECURE CREATOR ACCESS", color = BlueBright, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text("Welcome back.", color = White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(top = 10.dp))
                Text("Sign in with your MANIFEST Studio creator or administrator account.", color = Muted, fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 7.dp, bottom = 22.dp))
                OutlinedTextField(
                    value = email, onValueChange = { email = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Email address") }, singleLine = true, enabled = !busy,
                    shape = RoundedCornerShape(13.dp),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = BlueBright, unfocusedBorderColor = Line, focusedLabelColor = BlueBright, cursorColor = BlueBright)
                )
                Spacer(Modifier.height(13.dp))
                OutlinedTextField(
                    value = password, onValueChange = { password = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Password") }, singleLine = true, enabled = !busy,
                    shape = RoundedCornerShape(13.dp),
                    visualTransformation = if (passwordVisible) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    trailingIcon = { TextButton(onClick = { passwordVisible = !passwordVisible }, enabled = !busy) { Text(if (passwordVisible) "HIDE" else "SHOW", color = BlueBright, fontSize = 10.sp) } },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = BlueBright, unfocusedBorderColor = Line, focusedLabelColor = BlueBright, cursorColor = BlueBright)
                )
                if (!message.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(message, color = Color(0xFFFF8A8A), fontSize = 12.sp, lineHeight = 18.sp)
                }
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = { onSignIn(email, password) },
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    enabled = !busy && email.isNotBlank() && password.isNotBlank(),
                    shape = RoundedCornerShape(13.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Blue)
                ) {
                    if (busy) CircularProgressIndicator(modifier = Modifier.size(20.dp), color = White, strokeWidth = 2.dp)
                    else Text("SIGN IN SECURELY  →", fontWeight = FontWeight.ExtraBold, letterSpacing = .7.sp)
                }
                Spacer(Modifier.height(17.dp))
                HorizontalDivider(color = Line)
                Text("INVITE-ONLY ACCESS", color = Muted, fontSize = 9.sp, letterSpacing = 1.6.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 14.dp))
                Text("Use your existing MANIFEST Studio login. Analyst accounts are not created separately.", color = Muted, fontSize = 10.sp, lineHeight = 16.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 5.dp))
            }
        }
    }
}

@Composable
private fun RowScope.NavItem(icon: String, label: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .weight(1f)
            .background(if (selected) Color(0xFF142A43) else Color.Transparent, RoundedCornerShape(13.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(icon, fontSize = 21.sp, color = if (selected) BlueBright else Muted, fontWeight = FontWeight.Bold)
        Text(
            label,
            fontSize = 10.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            color = if (selected) BlueBright else Muted,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun AnalystSettingsScreen(updateVersion: String?, updateMessage: String, updateMandatory: Boolean, notificationsEnabled: Boolean, analysisRunning: Boolean, updateProgress: Float, updateCheckRunning: Boolean, updateDownloadActive: Boolean, updateReady: Boolean, onCheckUpdates: () -> Unit, onDownloadUpdate: () -> Unit, onInstallUpdate: () -> Unit, signedInEmail: String, signedInRole: String, onSignOut: () -> Unit, onBack: () -> Unit, onNotifications: () -> Unit, onOpenModels: () -> Unit, onOpenHelpFeature: (String) -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text("SETTINGS", color = BlueBright, fontSize = 12.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
            Text("Control your Analyst workspace.", color = White, fontSize = 25.sp, fontWeight = FontWeight.ExtraBold)
            Text("App status, notifications, offline models and updates.", color = Muted, fontSize = 13.sp)
        }
        item { Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("SIGNED-IN MANIFEST ACCOUNT", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text(signedInEmail, color = White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text("Studio role: " + signedInRole.replace("_", " ").uppercase(), color = BlueBright, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = onSignOut, modifier = Modifier.fillMaxWidth()) { Text("SIGN OUT") }
        } }
        item { Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("APP VERSION", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text(BuildConfig.VERSION_NAME + " (build " + BuildConfig.VERSION_CODE + ")", color = White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(if (analysisRunning) "Analysis is currently running." else "Analyst is ready.", color = if (analysisRunning) BlueBright else Muted, fontSize = 12.sp)
        } }
        item { Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("NOTIFICATIONS", color = White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(if (notificationsEnabled) "Enabled — Android can show analysis and model-download progress." else "Disabled — allow notifications to receive progress alerts.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
            Button(onClick = onNotifications, modifier = Modifier.fillMaxWidth()) { Text(if (notificationsEnabled) "MANAGE NOTIFICATION PERMISSION" else "ENABLE NOTIFICATIONS") }
        } }
        item { Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("AI MODEL LIBRARY", color = White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("Manage offline speech-recognition models and available downloads.", color = Muted, fontSize = 12.sp)
            OutlinedButton(onClick = onOpenModels, modifier = Modifier.fillMaxWidth()) { Text("MANAGE MODELS") }
        } }
        item { Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("APP UPDATE CENTRE", color = White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("Installed: " + BuildConfig.VERSION_NAME + " • build " + BuildConfig.VERSION_CODE, color = Muted, fontSize = 11.sp)
            Text((updateVersion?.let { "Available: " + it + if (updateMandatory) " — required." else "" }) ?: updateMessage, color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
            if (updateDownloadActive) {
                LinearProgressIndicator(progress = { updateProgress }, modifier = Modifier.fillMaxWidth(), color = Blue, trackColor = Line)
                Text("Downloading update: " + (updateProgress * 100).toInt() + "%", color = BlueBright, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            } else if (updateReady) {
                Text("Download complete. Ready for Android installation.", color = BlueBright, fontSize = 11.sp)
            }
            OutlinedButton(onClick = onCheckUpdates, modifier = Modifier.fillMaxWidth(), enabled = !updateCheckRunning && !updateDownloadActive) {
                Text(if (updateCheckRunning) "CHECKING…" else "CHECK FOR UPDATES")
            }
            if (updateReady) {
                Button(onClick = onInstallUpdate, modifier = Modifier.fillMaxWidth()) { Text("INSTALL UPDATE") }
            } else if (updateVersion != null) {
                Button(onClick = onDownloadUpdate, modifier = Modifier.fillMaxWidth(), enabled = !updateDownloadActive) {
                    Text(if (updateMessage.contains("failed", ignoreCase = true)) "RETRY DOWNLOAD" else "DOWNLOAD UPDATE")
                }
            }
        } }
        item {
            val guide=LocalWalkthrough.current
            if (guide!=null) OutlinedButton(onClick={guide.session.replay()},enabled=!analysisRunning,modifier=Modifier.fillMaxWidth()){Text("Replay interactive walkthrough")}
            GuidanceTopics(listOf(
            Triple("Choose a video", "Select a local video from Home. Analyst works with a temporary copy or selected URI; the original stays untouched.", "HOME"),
            Triple("Offline models", "Download a speech model in Model Library, then select it for offline transcription.", "MODELS"),
            Triple("Video orientation converter", "Convert any selected video to 16:9 landscape or 9:16 portrait. Fit preserves the full frame; the original is unchanged.", "ANALYSIS"),
            Triple("Subtitle and scene analysis", "Start offline analysis once a video and installed model are ready. Progress and cancellation are available in Analysis.", "ANALYSIS"),
            Triple("Review & export", "Use Results to review and edit suggestions, switch tabs, save SRT/VTT subtitles and export clips. Nothing is published automatically.", "RESULTS")
        ), onOpenHelpFeature) }
        item { OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("BACK TO HOME") } }
    }
}
@Composable
private fun HomeScreen(
    selectedName: String?,
    selectedModelName: String?,
    onChooseVideo: () -> Unit,
    onChoosePracticeVideo: () -> Unit,
    onOpenAnalysis: () -> Unit,
    onOpenResults: () -> Unit,
    onOpenModels: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compactHeader = maxWidth < 350.dp
                if (compactHeader) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Image(
                                painter = painterResource(id = R.drawable.manifest_wordmark),
                                contentDescription = "MANIFEST",
                                modifier = Modifier.width(142.dp).height(29.dp),
                                contentScale = ContentScale.Fit
                            )
                            Text("AI  /  ANALYST", color = BlueBright, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            StatusPill("ON-DEVICE", "●")
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Image(
                                painter = painterResource(id = R.drawable.manifest_wordmark),
                                contentDescription = "MANIFEST",
                                modifier = Modifier.width(142.dp).height(29.dp),
                                contentScale = ContentScale.Fit
                            )
                            Text("AI  /  ANALYST", color = BlueBright, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                        }
                        StatusPill("ON-DEVICE", "●")
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Your creative", color = White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 34.sp)
                Text("intelligence studio.", color = BlueBright, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 34.sp)
                Text("Private video analysis. Powerful tools. All on your device.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
        item {
            Box(
                Modifier.fillMaxWidth()
                    .background(
                        Brush.linearGradient(listOf(Color(0xFF123E70), Color(0xFF10233E), Color(0xFF101827))),
                        RoundedCornerShape(24.dp)
                    )
                    .padding(1.dp)
            ) {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Panel, RoundedCornerShape(23.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("✦", color = BlueBright, fontSize = 22.sp)
                        Spacer(Modifier.width(9.dp))
                        Text("VIDEO INTELLIGENCE", color = BlueBright, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                    }
                    Text("Get more from every frame.", color = White, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 28.sp)
                    Text("Generate timestamped subtitles, inspect scene changes and find speech-led clip ideas — privately on this device.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
                    Button(
                        onClick = onChooseVideo,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(15.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Blue)
                    ) {
                        Text("＋   ANALYSE A VIDEO", color = Color.White, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
                    }
                    if (LocalWalkthrough.current?.session?.current == "analyst.dashboard") {
                        Button(onClick=onOpenAnalysis,modifier=Modifier.fillMaxWidth().walkthroughSpotlight("analyst.dashboard","Analysis workspace","Open your analysis workspace.",BlueBright.toArgb())) {Text("Open analysis workspace")}
                    }
                    if (selectedName == null) {
                        OutlinedButton(onClick = onChoosePracticeVideo, modifier = Modifier.fillMaxWidth()) {
                            Text("Practise with sample video")
                        }
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FeatureCard("字幕", "SUBTITLES", "Timestamped captions", Modifier.weight(1f))
                FeatureCard("◈", "SCENE INSIGHTS", "Understand key moments", Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FeatureCard("◉", "PRIVATE WORKSPACE", "Your source video stays on device", Modifier.weight(1f))
                FeatureCard("▶", "SHORTS FINDER", "Discover standout clips", Modifier.weight(1f))
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("CURRENT PROJECT", color = White, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            }
            if (selectedName == null) {
                EmptyCard("Your workspace is clear", "Choose a video to begin. Your original file is never modified.")
            } else {
                Row(
                    Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).clickable(onClick = onOpenAnalysis).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(44.dp).background(Color(0xFF172B43), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                        Text("▶", color = BlueBright, fontSize = 18.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(selectedName, color = White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Selected video • Open analysis workspace", color = Muted, fontSize = 11.sp)
                    }
                    Text("›", color = BlueBright, fontSize = 26.sp)
                }
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp))
                    .clickable(onClick = onOpenModels).padding(15.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("MODEL LIBRARY", color = White, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 1.sp)
                    Text(selectedModelName ?: "No model selected • Download to enable speech analysis", color = Muted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                StatusPill("OPEN", "↓")
            }
        }
    }
}

@Composable
private fun AnalysisScreen(
    selectedName: String,
    videoUri: Uri?,
    hasVideo: Boolean,
    inspection: VideoInspection?,
    inspectionError: String?,
    selectionMessage: String?,
    isExportingVideo: Boolean,
    isConvertingLandscape: Boolean,
    landscapeProgress: Float,
    landscapeMessage: String?,
    landscapeError: String?,
    landscapeSavedUri: Uri?,
    isCompressingVideo: Boolean,
    compressionProgress: Float,
    compressionMessage: String?,
    compressionError: String?,
    compressionResult: String?,
    compressionPreset: VideoCompressionPreset,
    onSelectCompressionPreset: (VideoCompressionPreset) -> Unit,
    onCompressVideo: () -> Unit,
    onCancelCompression: () -> Unit,
    onConvertLandscape: () -> Unit,
    onConvertPortrait: () -> Unit,
    onCancelLandscape: () -> Unit,
    onOpenLandscape: () -> Unit,
    onRetryInspection: () -> Unit,
    onChooseVideo: () -> Unit,
    onChoosePracticeVideo: () -> Unit,
    practiceSource: Boolean,
    practiceResultsReady: Boolean,
    onOpenResults: () -> Unit,
    selectedModelName: String?,
    isModelInstalled: Boolean,
    isRunning: Boolean,
    isCancelling: Boolean,
    isCompleted: Boolean,
    progress: Float,
    stage: String,
    timing: AnalysisTiming?,
    error: String?,
    hasTranscript: Boolean,
    importedSubtitleName: String?,
    onChooseSubtitles: () -> Unit,
    sceneAnalysis: SceneAnalysisResult?,
    shortsCandidates: List<ShortsCandidate>,
    onStartAnalysis: () -> Unit,
    onCancelAnalysis: () -> Unit,
    onOpenModels: () -> Unit
) {
    // The display only samples the clock. All actual timing state belongs to
    // the foreground analysis job, never to a LazyColumn item or Activity.
    val guide = LocalWalkthrough.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var displayClockMs by remember(timing?.startedAtMs) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(lifecycle, isRunning, timing?.startedAtMs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            displayClockMs = SystemClock.elapsedRealtime()
            if (isRunning && timing != null) {
                while (isActive) {
                    delay(1000L)
                    displayClockMs = SystemClock.elapsedRealtime()
                }
            }
        }
    }

    fun phaseStatus(phase: AnalysisPhase): String = when {
        timing?.activePhase == phase && isCancelling -> "CANCELLING"
        timing?.activePhase == phase && isRunning -> "RUNNING"
        timing?.activePhase == phase && !isCompleted -> "STOPPED"
        timing?.completedPhaseMs?.containsKey(phase) == true || isCompleted -> "DONE"
        else -> "WAITING"
    }

    fun elapsedFor(phase: AnalysisPhase): Long? = timing?.phaseElapsedMs(phase, displayClockMs)

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(17.dp)
    ) {
        item {
            Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("SPEECH INPUT", color = BlueBright, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp, letterSpacing = 1.sp)
                    Text(
                        importedSubtitleName?.let { "Using subtitles: $it" } ?: "Have an SRT or VTT subtitle file?",
                        color = White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp
                    )
                    Text("Import existing captions to skip audio transcription and model downloads. Video and subtitle timings are kept together.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                    OutlinedButton(onClick = onChooseSubtitles, enabled = !isRunning, modifier = Modifier.fillMaxWidth()) {
                        Text(if (importedSubtitleName == null) "Import SRT / VTT subtitles" else "Replace subtitle file")
                    }
                }
            }
        }
        if (guide?.session?.current != null) item {
            val current=guide.session.current
            Column(Modifier.fillMaxWidth().padding(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if (current=="analyst.dashboard" && guide.session.complete) {
                    Text("Analysis workspace is open",modifier=Modifier.walkthroughSpotlight("analyst.dashboard","Workspace","The workspace is open.",BlueBright.toArgb()))
                }
                if (current=="analyst.sample") {
                    if (practiceSource && inspection!=null) Text("Sample loaded: ${inspection.width} × ${inspection.height}",modifier=Modifier.walkthroughSpotlight("analyst.sample","Sample video","The built-in sample passed inspection.",BlueBright.toArgb()))
                    else if (!practiceSource || inspectionError != null) {
                        OutlinedButton(onClick=onChoosePracticeVideo,enabled=!isRunning && !isExportingVideo,modifier=Modifier.fillMaxWidth().walkthroughSpotlight("analyst.sample","Built-in sample","Load and inspect the packaged sample video.",BlueBright.toArgb(), !hasVideo || practiceSource)) {Text(if (hasVideo) "Load or restore practice sample" else "Load sample video")}
                        if (hasVideo && !practiceSource) Text("Save or export your existing results before switching to the sample.",color=Muted)
                    } else Text("Inspecting practice sample…",color=Muted)
                }
                if (current=="analyst.prepare" && practiceSource && inspection!=null) {
                    Text("${inspection.width} × ${inspection.height} · ${inspection.durationMs/1000}s")
                    Button(onClick={guide.session.record("analyst.prepare","validation-reviewed")},modifier=Modifier.fillMaxWidth().walkthroughSpotlight("analyst.prepare","Validate video","Review resolution and duration, then confirm.",BlueBright.toArgb())) {Text("Confirm video details")}
                }
                if (current=="analyst.analyze" && practiceSource && inspection!=null) {
                    Button(onClick=onStartAnalysis,enabled=!isRunning,modifier=Modifier.fillMaxWidth().walkthroughSpotlight("analyst.analyze","Run analysis","Run the real local scene scan. The sample uses a manual caption template without pretending speech was transcribed.",BlueBright.toArgb())) {Text("Start sample analysis")}
                }
                if (current=="analyst.progress" && practiceSource && inspection!=null) {
                    Column(Modifier.fillMaxWidth().walkthroughSpotlight("analyst.progress","Analysis progress","Wait for successful processing. If it fails, retry the scan.",BlueBright.toArgb())) {
                        Text(stage); LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth())
                        if (error!=null) Text(error,color=Color(0xFFFFB4AB))
                        if (isRunning) OutlinedButton(onClick=onCancelAnalysis,enabled=!isCancelling){Text("Cancel analysis")}
                        else if (!practiceResultsReady) Button(onClick=onStartAnalysis,enabled=inspection!=null){Text("Retry sample analysis")}
                    }
                }
                if (current=="analyst.review" && practiceResultsReady) {
                    Button(onClick=onOpenResults,modifier=Modifier.fillMaxWidth().walkthroughSpotlight("analyst.review","Review results","Open the generated scene analysis and review draft.",BlueBright.toArgb())) {Text("Review results")}
                }
                if (current in listOf("analyst.review","analyst.shorts-scenes","analyst.subtitles-export") &&
                    practiceSource && inspection!=null && !practiceResultsReady) {
                    Text("Restore the local analysis to resume your saved step.",color=Muted)
                    Button(onClick=onStartAnalysis,enabled=!isRunning){Text("Restore sample analysis")}
                    if (isRunning) LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth())
                }
                if (current !in listOf("analyst.dashboard","analyst.sample") && (!practiceSource || inspectionError!=null)) {
                    Text("Reload the built-in sample to resume this practice. Your saved walkthrough steps are retained.",color=Muted)
                    Button(onClick=onChoosePracticeVideo,enabled=!isRunning && !isExportingVideo){Text("Reload practice sample")}
                }
            }
        }
        item {
            ScreenHeading("ANALYSIS WORKSPACE", "Every frame. Every detail.", "Your video is processed privately on this device.")
        }
        item {
            if (videoUri != null) {
                if (inspection != null && !isRunning && !isExportingVideo) {
                    VideoPreview(videoUri = videoUri, title = selectedName)
                } else {
                    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(selectedName, color = White, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        Text(if (isRunning || isExportingVideo) "Preview paused during processing" else if (inspectionError != null) "Video selected • details unavailable" else "Video selected • reading details",
                            color = Muted, fontSize = 12.sp)
                    }
                }
            } else {
                Box(
                    Modifier.fillMaxWidth().height(205.dp)
                        .background(Brush.linearGradient(listOf(Color(0xFF102A48), Color(0xFF080E18), Color(0xFF101B2B))), RoundedCornerShape(22.dp)),
                    contentAlignment = Alignment.Center
                ) { Text("SELECT A VIDEO TO PREVIEW", color = Muted, fontWeight = FontWeight.Bold) }
            }
        }
        item {
            if (inspection != null) {
                Text(
                    "${inspection.width} × ${inspection.height} • ${inspection.durationMs / 1000}s • " +
                        if (inspection.isLandscape) "Landscape video" else if (inspection.isPortrait) "Portrait video" else "Square video",
                    color = BlueBright, fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                )
                if (!inspection.isLandscape) {
                    Text(
                        "For full-length MANIFEST uploads, convert to landscape below. Your original file will not be cropped or changed.",
                        color = Color(0xFFFFC66D), fontSize = 11.sp, lineHeight = 16.sp
                    )
                }
            } else if (inspectionError != null) {
                Text(inspectionError, color = Color(0xFFFF9B9B), fontSize = 11.sp)
                if (!isRunning) OutlinedButton(onClick = onRetryInspection, modifier = Modifier.fillMaxWidth()) {
                    Text("RETRY VIDEO DETAILS")
                }
            } else if (hasVideo) {
                Text("Reading video details…", color = Muted, fontSize = 11.sp)
            }
            if (selectionMessage != null) Text(selectionMessage, color = Color(0xFFFFC66D), fontSize = 11.sp)
            if (!isRunning && hasVideo) OutlinedButton(onClick = onChooseVideo, enabled = !isExportingVideo, modifier = Modifier.fillMaxWidth()) {
                Text("SELECT ANOTHER VIDEO")
            }
        }
        if (inspection != null || isConvertingLandscape || landscapeMessage != null || landscapeError != null) item {
            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(15.dp)).padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("VIDEO ORIENTATION CONVERTER", color = BlueBright, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                Text("Convert the complete video between 16:9 landscape (1280 × 720) and 9:16 portrait (720 × 1280). Fit keeps the full picture visible with padding instead of stretching or cutting off edges.",
                    color = Muted, fontSize = 12.sp, lineHeight = 16.sp)
                Text("Creates a separate MP4, preserves audio and duration, and leaves your original untouched. No AI model or completed analysis required.",
                    color = Muted, fontSize = 11.sp)
                GuidedFeature("orientation-export", "Convert video orientation", "Convert portrait videos to landscape or landscape videos to portrait. Fit preserves the entire picture; your source stays unchanged.", "Choose an output orientation, save the MP4 and wait for verification.", landscapeSavedUri?.toString()) { guideModifier ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isConvertingLandscape) {
                    LinearProgressIndicator(progress = { landscapeProgress }, modifier = Modifier.fillMaxWidth(), color = Blue, trackColor = Line)
                    Text("${(landscapeProgress * 100).toInt()}%", color = BlueBright, fontSize = 12.sp)
                    OutlinedButton(onClick = onCancelLandscape, modifier = Modifier.fillMaxWidth()) { Text("CANCEL CONVERSION") }
                } else {
                    Button(onClick = onConvertLandscape, modifier = Modifier.fillMaxWidth().then(guideModifier),
                        enabled = hasVideo && inspection != null && !isRunning && !isExportingVideo) {
                        Text("CONVERT TO LANDSCAPE 16:9", fontWeight = FontWeight.Bold)
                    }
                    Button(onClick = onConvertPortrait, modifier = Modifier.fillMaxWidth(),
                        enabled = hasVideo && inspection != null && !isRunning && !isExportingVideo) {
                        Text("CONVERT TO PORTRAIT 9:16", fontWeight = FontWeight.Bold)
                    }
                    if (landscapeSavedUri != null) {
                        OutlinedButton(onClick = onOpenLandscape, modifier = Modifier.fillMaxWidth()) { Text("OPEN SAVED MP4") }
                    }
                }
                landscapeMessage?.let { Text(it, color = BlueBright, fontSize = 12.sp) }
                landscapeError?.let { Text(it, color = Color(0xFFFF9B9B), fontSize = 12.sp) }
                }
                }
            }
        }
        if (hasVideo || isCompressingVideo || compressionMessage != null || compressionError != null) item {
            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("REDUCE VIDEO FILE SIZE", color = BlueBright, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                Text("Re-encode the complete video locally as H.264/AAC. The original stays untouched. All presets target 43 MB or less to leave room under 45 MB; actual size depends on video length, motion and source quality.", color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    VideoCompressionPreset.entries.forEach { preset ->
                        if (compressionPreset == preset) Button(onClick = { onSelectCompressionPreset(preset) }, enabled = !isCompressingVideo,
                            modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 5.dp, vertical = 9.dp)) {
                            Text(preset.label, fontSize = 11.sp)
                        } else OutlinedButton(onClick = { onSelectCompressionPreset(preset) }, enabled = !isCompressingVideo,
                            modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 5.dp, vertical = 9.dp)) {
                            Text(preset.label, fontSize = 11.sp)
                        }
                    }
                }
                Text(when (compressionPreset) {
                    VideoCompressionPreset.LIGHT -> "Light: prioritises clarity; targets about 43 MB or less."
                    VideoCompressionPreset.BALANCED -> "Balanced: 720p ceiling; targets about 42 MB or less."
                    VideoCompressionPreset.STRONG -> "Strong: 480p ceiling; targets about 35 MB or less."
                }, color = Muted, fontSize = 11.sp)
                if (isCompressingVideo) {
                    LinearProgressIndicator(progress = { compressionProgress }, modifier = Modifier.fillMaxWidth(), color = Blue, trackColor = Line)
                    Text("${(compressionProgress * 100).toInt()}%", color = BlueBright, fontSize = 12.sp)
                    OutlinedButton(onClick = onCancelCompression, modifier = Modifier.fillMaxWidth()) { Text("CANCEL COMPRESSION") }
                } else {
                    Button(onClick = onCompressVideo, enabled = hasVideo && inspection != null && !isRunning && !isExportingVideo,
                        modifier = Modifier.fillMaxWidth()) {
                        Text("COMPRESS VIDEO & SAVE COPY", fontWeight = FontWeight.Bold)
                    }
                }
                compressionMessage?.let { Text(it, color = BlueBright, fontSize = 12.sp) }
                compressionResult?.let { Text(it, color = Color(0xFF8FE0A2), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                compressionError?.let { Text(it, color = Color(0xFFFF9B9B), fontSize = 12.sp) }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("ANALYSIS PROGRESS", color = White, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
                Text("${(progress * 100).toInt()}%", color = BlueBright, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            }
            timing?.let { jobTiming ->
                Text(
                    "Elapsed time: " + formatAnalysisDuration(jobTiming.totalElapsedMs(displayClockMs)),
                    color = BlueBright, fontSize = 13.sp, fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(7.dp),
                color = Blue,
                trackColor = Color(0xFF1D2B3E)
            )
            if (isRunning) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = onCancelAnalysis, enabled = !isCancelling, modifier = Modifier.fillMaxWidth()) {
                    Text(if (isCancelling) "CANCELLING…" else "CANCEL ANALYSIS")
                }
                if (isCancelling) {
                    Text("Stopping processing and releasing temporary resources. Your original video is safe.",
                        color = Muted, fontSize = 12.sp)
                }
            }
        }
        item {
            Text("PROCESSING STAGES", color = White, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 1.sp)
            Spacer(Modifier.height(8.dp))
            StageRow("01", "Video inspection", "Resolution, duration and orientation", if (inspection != null) "DONE" else "WAITING")
            StageRow("02", "Audio preparation", "Verifying the speech model and extracting audio",
                phaseStatus(AnalysisPhase.PREPARATION), elapsedFor(AnalysisPhase.PREPARATION))
            StageRow("03", "Speech recognition", "Transcribing dialogue and creating timestamps",
                phaseStatus(AnalysisPhase.SPEECH), elapsedFor(AnalysisPhase.SPEECH))
            StageRow("04", "Scene change detection", "Scanning frames for visual transitions",
                phaseStatus(AnalysisPhase.SCENES), elapsedFor(AnalysisPhase.SCENES))
            StageRow("05", "Visual content recognition", "Recognising objects and visual categories on device",
                phaseStatus(AnalysisPhase.VISUAL), elapsedFor(AnalysisPhase.VISUAL))
            StageRow("06", "Shorts & story generation", "Building clip candidates and story suggestions",
                phaseStatus(AnalysisPhase.STORY), elapsedFor(AnalysisPhase.STORY))
        }
        item {
            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(15.dp)).padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("OFFLINE MODEL", color = BlueBright, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
                Text(selectedModelName ?: "No model selected", color = White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(if (isModelInstalled) "Ready on this device. Analysis runs locally." else "Download a model before starting speech analysis.", color = Muted, fontSize = 11.sp)
                OutlinedButton(onClick = onOpenModels, modifier = Modifier.fillMaxWidth()) { Text("OPEN MODEL LIBRARY", color = BlueBright) }
            }
        }
        if (isRunning || stage != "Ready") item { Text(stage, color = BlueBright, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
        if (error != null) item { Text(error, color = Color(0xFFFF9B9B), fontSize = 12.sp) }
        item {
            InfoCard("YOUR ORIGINAL VIDEO IS SAFE", "Audio is processed locally. Temporary working files are cleared when analysis ends; your original video and downloaded model remain untouched.")
        }
        item {
            Button(
                onClick = when { isRunning -> onCancelAnalysis; hasTranscript -> onOpenResults; hasVideo && isModelInstalled -> onStartAnalysis; hasVideo -> onOpenModels; else -> onChooseVideo },
                enabled = !isCancelling && !isExportingVideo && (isRunning || hasTranscript || !hasVideo || !isModelInstalled || inspection != null),
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(15.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Blue)
            ) {
                Text(when { isCancelling -> "CANCELLING…"; isRunning -> "CANCEL ANALYSIS"; hasTranscript -> "VIEW SUBTITLE RESULTS"; hasVideo && isModelInstalled -> "START OFFLINE ANALYSIS"; hasVideo -> "DOWNLOAD A MODEL FIRST"; else -> "SELECT A VIDEO" }, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.8.sp)
            }
            Text(
                when { isCancelling -> "Waiting for safe cleanup before another analysis."; isRunning -> "Cancel safely; temporary files will be cleaned."; stage.startsWith("Analysis cancelled") || stage.startsWith("Previous analysis was interrupted") -> "Your selected video is ready for another analysis."; hasTranscript && practiceSource -> "Practice scene scan complete. The editable manual caption is not speech recognition."; hasTranscript -> "Speech recognition is complete. Export subtitles from Results."; hasVideo && isModelInstalled -> "The selected model will process this video on this device."; else -> "No simulated AI results are shown." },
                color = Muted, fontSize = 11.sp, lineHeight = 16.sp
            )
        }
    }
}

@Composable
private fun ResultsScreen(
    tab: String,
    onTab: (String) -> Unit,
    hasVideo: Boolean,
    selectedName: String,
    videoUri: Uri?,
    durationMs: Long?,
    finalAnalysisElapsedMs: Long?,
    clipExportProgress: Float,
    clipExportMessage: String?,
    clipExportError: String?,
    savedClipUri: Uri?,
    savedClipName: String,
    isExportingClip: Boolean,
    clipExportBlocked: Boolean,
    onExportClip: (Long, Long, String, Boolean) -> Unit,
    transcription: TranscriptionResult?,
    sceneAnalysis: SceneAnalysisResult?,
    trailerAccessToken: String?,
    visualLabels: List<VisualLabel>,
    storySuggestions: StorySuggestions?,
    genreText: String,
    keywordText: String,
    onGenreTextChange: (String) -> Unit,
    onKeywordTextChange: (String) -> Unit,
    aiGenerating: Boolean,
    aiError: String?,
    onGenerateAi: () -> Unit,
    onStoryDraftChange: (StorySuggestions) -> Unit,
    shortsCandidates: List<ShortsCandidate>,
    shortsStartText: String,
    shortsEndText: String,
    cropVertical: Boolean,
    onShortsChange: (String, String, Boolean) -> Unit,
    editedSegments: List<SubtitleSegment>,
    captionDrafts: List<AnalystCaptionDraft>,
    onEditSegment: (Int, AnalystCaptionDraft) -> Unit,
    canSaveEdits: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    editSaveStatus: String,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSave: () -> Unit,
    onChooseVideo: () -> Unit,
    onImportSubtitles: () -> Unit,
    onExportSrt: () -> Unit,
    onExportVtt: () -> Unit
) {
    val context = LocalContext.current
    val trailerScope = rememberCoroutineScope()
    var trailerNarration by remember(videoUri) { mutableStateOf("") }
    var trailerMessage by remember(videoUri) { mutableStateOf("") }
    var generatingTrailer by remember(videoUri) { mutableStateOf(false) }
    val trailerRanges = remember(durationMs, sceneAnalysis) {
        if (durationMs == null || sceneAnalysis == null) emptyList()
        else TrailerScenePlan.suggest(durationMs, sceneAnalysis.changes.map { it.timestampMs })
    }
    val guide = LocalWalkthrough.current
    val tabs = listOf("Overview", "Subtitles", "Scenes", "Visual", "Shorts", "Edit")
    val walkthroughResultList=androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(guide?.session?.current,guide?.revision,tab,captionDrafts.size) {
        when(guide?.session?.current) {
            "analyst.review" -> walkthroughResultList.scrollToItem(4)
            "analyst.shorts-scenes" -> walkthroughResultList.scrollToItem(if (tab=="Shorts") 4 else 3)
            "analyst.subtitles-export" -> if (tab=="Edit" && captionDrafts.isNotEmpty()) walkthroughResultList.scrollToItem(4)
        }
    }
    val customStart = shortsStartText.toLongOrNull()
    val customEnd = shortsEndText.toLongOrNull()
    val customRangeValid = customStart != null && customEnd != null && customStart >= 0L && customEnd > customStart &&
        (durationMs == null || customEnd <= durationMs)
    Column(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth(),
        state=walkthroughResultList,
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            ScreenHeading("ANALYSIS RESULTS", "Your story, understood.", "Review every suggestion before sending anything to Studio.")
        }
        item {
            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp)) {
                Text("CURRENT PROJECT", color = BlueBright, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 1.4.sp)
                Spacer(Modifier.height(7.dp))
                Text(if (hasVideo) selectedName else "No video analysed yet", color = White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(if (transcription != null) "Local analysis results ready for creator review" else if (hasVideo) "Selected video • Analysis not yet completed" else "Choose a video to prepare your first results package.", color = Muted, fontSize = 12.sp)
                if (finalAnalysisElapsedMs != null) {
                    Spacer(Modifier.height(6.dp))
                    Text("Total analysis time: " + formatAnalysisDuration(finalAnalysisElapsedMs),
                        color = BlueBright, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        item {
            if (clipExportMessage != null || clipExportError != null || isExportingClip) {
                Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(clipExportError ?: clipExportMessage ?: "Exporting MP4…", color = if (clipExportError != null) Color(0xFFFF9B9B) else BlueBright, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    if (isExportingClip) {
                        LinearProgressIndicator(progress = { clipExportProgress }, modifier = Modifier.fillMaxWidth(), color = Blue, trackColor = Line)
                        Text("Preparing clip: " + (clipExportProgress * 100).toInt() + "%", color = Muted, fontSize = 10.sp)
                    } else if (savedClipUri != null && clipExportError == null) {
                        VideoPreview(videoUri = savedClipUri, title = savedClipName)
                    }
                }
            }
        }
        item {
            GuidedFeature("results-tabs", "Explore your results", "Overview, Subtitles, Scenes, Visual, Shorts and Edit show different results from the selected project.", "Tap a different result tab to explore it.", tab) { guideModifier ->
            Row(Modifier.fillMaxWidth().then(guideModifier), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                tabs.forEach { item ->
                    val active = item == tab
                    Box(
                        Modifier.weight(1f).walkthroughSpotlight("analyst.shorts-scenes","Review scenes","Open the Scenes tab to review the sampled video transitions.",BlueBright.toArgb(),item=="Scenes" && guide?.session?.has("scenes-opened")==false)
                            .walkthroughSpotlight("analyst.shorts-scenes","Short clip","Open Shorts and export the practice clip.",BlueBright.toArgb(),item=="Shorts" && guide?.session?.has("scenes-opened")==true && tab!="Shorts")
                            .background(if (active) Color(0xFF153A62) else Panel, RoundedCornerShape(10.dp))
                            .clickable { onTab(item) }.padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(item, color = if (active) BlueBright else Muted, fontSize = 11.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
            }
        }
        item {
            when (tab) {
                "Overview" -> if (storySuggestions == null) {
                    ResultCard("STORY AI", "Run analysis to generate editable synopsis, description, genre and keyword drafts from the actual transcript and visual labels.")
                } else Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                    Button(onClick = onGenerateAi, enabled = !aiGenerating && transcription != null && transcription.modelId!=PRACTICE_MODEL, modifier = Modifier.fillMaxWidth()) {
                        Text(if (aiGenerating) "GENERATING AI METADATA…" else "GENERATE AI SYNOPSIS & ADVISORY")
                    }
                    if (aiGenerating) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Blue, trackColor = Line)
                    if (aiError != null) Text(aiError, color = if (aiError.startsWith("AI draft generated")) BlueBright else Color(0xFFFFB4AB), fontSize = 11.sp, lineHeight = 16.sp)
                    OutlinedTextField(value = storySuggestions.synopsis, onValueChange = { onStoryDraftChange(storySuggestions.copy(synopsis = it)) }, modifier = Modifier.fillMaxWidth().walkthroughSpotlight("analyst.review","Review results","The editable synopsis and analysis review are open.",BlueBright.toArgb(),guide?.session?.complete==true), label = { Text("Synopsis") }, minLines = 3)
                    OutlinedTextField(value = storySuggestions.shortDescription, onValueChange = { onStoryDraftChange(storySuggestions.copy(shortDescription = it)) }, modifier = Modifier.fillMaxWidth(), label = { Text("Content advisory / Viewer guidance") }, supportingText = { Text("Up to five single words, separated by commas. Review before publishing.") }, minLines = 1)
                    OutlinedTextField(value = storySuggestions.extendedDescription, onValueChange = { onStoryDraftChange(storySuggestions.copy(extendedDescription = it)) }, modifier = Modifier.fillMaxWidth(), label = { Text("Extended description") }, minLines = 4)
                    OutlinedTextField(value = genreText, onValueChange = onGenreTextChange, modifier = Modifier.fillMaxWidth(), label = { Text("Genres (comma separated)") }, minLines = 1)
                    OutlinedButton(
                        enabled = genreText.isNotBlank(),
                        onClick = {
                            val labels = genreText.split(',', '\n', '\r').map { it.trim().replace(Regex("\\s+"), " ") }
                                .filter { it.isNotBlank() }.distinctBy { it.lowercase(java.util.Locale.ROOT) }
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("MANIFEST genres", labels.joinToString(", ")))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("COPY GENRES FOR STUDIO") }
                    OutlinedTextField(value = keywordText, onValueChange = onKeywordTextChange, modifier = Modifier.fillMaxWidth(), label = { Text("Keywords (comma separated)") }, minLines = 2)
                    ResultCard("VISUAL CONTENT CATEGORIES", storySuggestions.visualCategories.joinToString(" • ").ifBlank { "No broad visual category confidently matched." })

                    ResultCard("CONTENT ADVISORY REVIEW", "AI suggestions are not a certified age rating. Check the complete video and correct every advisory before publishing.")
                }
                "Subtitles" -> {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ResultCard("SUBTITLE TRACK", if (transcription == null) "Upload an existing SRT or WebVTT file, or run offline speech analysis to create subtitles." else "${transcription.segments.size} caption segments • ${transcription.modelId} • ${transcription.detectedLanguage ?: "Imported or language auto-detected"}")
                        Button(onClick = onImportSubtitles, modifier = Modifier.fillMaxWidth()) {
                            Text(if (transcription == null) "UPLOAD SRT / VTT SUBTITLES" else "REPLACE SUBTITLE FILE")
                        }
                        if (transcription != null) {
                            editedSegments.take(80).forEach { segment ->
                                Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).padding(12.dp)) {
                                    Text("\${formatSubtitleTime(segment.startMs)} – \${formatSubtitleTime(segment.endMs)}", color = BlueBright, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    Text(segment.text, color = White, fontSize = 12.sp)
                                }
                            }
                            if (editedSegments.size > 80) Text("Showing first 80 captions. All valid captions are included in exports.", color = Muted, fontSize = 10.sp)
                            Button(onClick = onExportSrt, modifier = Modifier.fillMaxWidth()) { Text("EXPORT SRT") }
                            OutlinedButton(onClick = onExportVtt, modifier = Modifier.fillMaxWidth()) { Text("EXPORT WEBVTT", color = BlueBright) }
                        }
                    }
                }
                "Scenes" -> if (sceneAnalysis == null) {
                    ResultCard("SCENE CHANGES", "Run analysis to inspect visual transitions. These timestamps identify visual changes, not the meaning or safety of a scene.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ResultCard("VISUAL TRANSITIONS", "${sceneAnalysis.changes.size} transition candidates • ${sceneAnalysis.sampledFrames} frames sampled • ${sceneAnalysis.samplingIntervalMs / 1000}s sampling interval")
                        if (trailerRanges.isNotEmpty() && durationMs != null) {
                            ResultCard("TRAILER PLAN", "Opening-scene suggestions for a promotional trailer. Review every clip and narration for spoilers in Studio before submitting.")
                            Text(trailerRanges.joinToString("\n") { "${formatSubtitleTime(it.startMs)} – ${formatSubtitleTime(it.endMs)}" },
                                color = White, fontSize = 12.sp, lineHeight = 18.sp)
                            Button(onClick = {
                                val token = trailerAccessToken
                                val transcript = transcription
                                if (token == null || transcript == null) {
                                    trailerMessage = "Sign in and complete speech analysis first."
                                } else {
                                    generatingTrailer = true; trailerMessage = "Generating opening-scene narration…"
                                    trailerScope.launch {
                                        try {
                                            val seconds = trailerRanges.sumOf { it.endMs - it.startMs } / 1000L
                                            trailerNarration = OpenRouterStoryClient.generateTrailerNarration(token, transcript, visualLabels,
                                                TrailerScenePlan.openingCutoff(durationMs), (seconds * 2L).toInt().coerceIn(8, 65))
                                            trailerMessage = "Draft ready. Review and edit before copying."
                                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                        catch (e: Exception) { trailerMessage = e.message ?: "Trailer narration unavailable. Write your own below." }
                                        finally { generatingTrailer = false }
                                    }
                                }
                            }, enabled = !generatingTrailer, modifier = Modifier.fillMaxWidth()) {
                                Text(if (generatingTrailer) "GENERATING NARRATION…" else "GENERATE TRAILER NARRATION")
                            }
                            if (trailerMessage.isNotBlank()) Text(trailerMessage, color = Muted, fontSize = 11.sp)
                            OutlinedTextField(value = trailerNarration, onValueChange = { trailerNarration = it },
                                modifier = Modifier.fillMaxWidth(), label = { Text("Review / edit trailer narration") }, minLines = 3)
                            OutlinedButton(onClick = {
                                val plan = org.json.JSONObject().put("format", "oaflix-trailer-plan-1")
                                    .put("sourceName", selectedName).put("durationMs", durationMs)
                                    .put("narration", trailerNarration)
                                val ranges = org.json.JSONArray()
                                trailerRanges.forEach { ranges.put(org.json.JSONObject().put("startMs", it.startMs).put("endMs", it.endMs)) }
                                plan.put("ranges", ranges)
                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("MANIFEST Trailer Plan", plan.toString()))
                                trailerMessage = "Copied. Open Studio → Trailer AI → Import Analyst plan."
                            }, enabled = !generatingTrailer, modifier = Modifier.fillMaxWidth()) { Text("COPY TRAILER PLAN FOR STUDIO") }
                        }
                        sceneAnalysis.changes.take(100).forEachIndexed { index, change ->
                            val clipEnd = sceneAnalysis.changes.getOrNull(index + 1)?.timestampMs ?: durationMs ?: 0L
                            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(10.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("${index + 1}", color = BlueBright, fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("${formatSubtitleTime(change.timestampMs)} – ${formatSubtitleTime(clipEnd)}", color = White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        Text("Visual difference ${(change.visualDifference * 100).toInt()}%", color = Muted, fontSize = 10.sp)
                                    }
                                }
                                Button(onClick = { onExportClip(change.timestampMs, clipEnd, "MANIFEST-scene-${index + 1}", cropVertical) }, modifier = Modifier.fillMaxWidth(), enabled = videoUri != null && clipEnd > change.timestampMs && !isExportingClip && !clipExportBlocked) {
                                    Text("EXPORT SCENE MP4", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Text("Scene-change detection only. It does not identify violence, smoking, nudity or other semantic content.", color = Muted, fontSize = 11.sp)
                    }
                }
                "Visual" -> if (visualLabels.isEmpty()) {
                    ResultCard("VISUAL RECOGNITION", "On-device image labelling results will appear here after analysis. Labels are broad visual hints, not a safety verdict.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        ResultCard("RECOGNISED VISUAL ELEMENTS", "${visualLabels.size} labels from sampled frames. Confidence is a model score, not certainty.")
                        visualLabels.forEach { label ->
                            Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(11.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(label.text, color = White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text("Around ${formatSubtitleTime(label.timestampMs)}", color = Muted, fontSize = 10.sp)
                                }
                                Text("${(label.confidence * 100).toInt()}%", color = BlueBright, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                    }
                }
                "Shorts" -> if (shortsCandidates.isEmpty()) {
                    ResultCard("SHORTS SUGGESTIONS", "Speech and dialogue-based candidates will appear here after transcription. Review every suggested moment before export.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (guide?.session?.current=="analyst.shorts-scenes" && guide.session.has("scenes-opened") && durationMs != null) {
                            Button(onClick={onExportClip(0L,minOf(5000L,durationMs),"MANIFEST-practice-short",false)},
                                enabled=videoUri!=null && durationMs>0 && !isExportingClip && !clipExportBlocked,
                                modifier=Modifier.fillMaxWidth().walkthroughSpotlight("analyst.shorts-scenes","Export clip","Save the five-second practice interval as a real MP4. Wait for the save to finish.",BlueBright.toArgb())){Text("EXPORT PRACTICE MP4")}
                        }
                        ResultCard("SHORTS AI CANDIDATES", if (transcription?.modelId==PRACTICE_MODEL) "The sample has a manual practice clip range. No AI shortlist was generated." else "${shortsCandidates.size} candidate moments ranked using speech continuity, dialogue cues and caption density. This is a review shortlist, not a guarantee of virality.")
                        Text("CUSTOM CLIP RANGE", color = BlueBright, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(value = shortsStartText, onValueChange = { onShortsChange(it.filter(Char::isDigit), shortsEndText, cropVertical) }, modifier = Modifier.weight(1f), label = { Text("Start (ms)") }, singleLine = true)
                            OutlinedTextField(value = shortsEndText, onValueChange = { onShortsChange(shortsStartText, it.filter(Char::isDigit), cropVertical) }, modifier = Modifier.weight(1f), label = { Text("End (ms)") }, singleLine = true)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cropVertical, onCheckedChange = { onShortsChange(shortsStartText, shortsEndText, it) })
                            Column {
                                Text(if (cropVertical) "Portrait 9:16 output" else "Keep source orientation", color = White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text(if (cropVertical) "Centre-crops landscape or portrait footage to a vertical Short." else "Exports the clip in its original orientation; landscape clips are for regular video posts, not YouTube Shorts.", color = Muted, fontSize = 10.sp, lineHeight = 14.sp)
                            }
                        }
                        Button(onClick = { onExportClip(customStart!!, customEnd!!, "MANIFEST-custom-short", cropVertical) }, modifier = Modifier.fillMaxWidth(), enabled = videoUri != null && customRangeValid && !isExportingClip && !clipExportBlocked) {
                            Text("EXPORT CUSTOM MP4", fontWeight = FontWeight.Bold)
                        }
                        shortsCandidates.sortedByDescending { it.highlightScore }.forEachIndexed { index, candidate ->
                            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("CANDIDATE ${index + 1} • SCORE ${candidate.highlightScore}/100", color = BlueBright, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                                Text("${formatSubtitleTime(candidate.startMs)} – ${formatSubtitleTime(candidate.endMs)}", color = White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                Text("${candidate.captionCount} caption segments • ${(candidate.speechCoverage * 100).toInt()}% speech coverage • ${candidate.reason}", color = Muted, fontSize = 10.sp)
                                Button(onClick = { onShortsChange(candidate.startMs.toString(), candidate.endMs.toString(), cropVertical) }, modifier = Modifier.fillMaxWidth()) {
                                    Text("USE THIS RANGE", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Text("The ranking uses local transcript signals and should be treated as an editing aid, not a prediction of audience engagement.", color = Muted, fontSize = 11.sp)
                    }
                }
                else -> if (transcription == null) {
                    ResultCard("SUBTITLE EDITOR", "Run speech analysis first. You will be able to correct every caption and its timing before exporting.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (guide?.session?.current=="analyst.subtitles-export" && captionDrafts.isNotEmpty()) {
                            val cue=captionDrafts.first()
                            val keyboard=androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                            if (!guide.session.has("subtitle-edited")) {
                                var entry by remember { mutableStateOf("") }
                                Column(Modifier.fillMaxWidth().walkthroughSpotlight("analyst.subtitles-export","Edit subtitle","Enter your own caption, then save the edit.",BlueBright.toArgb()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(value=entry,onValueChange={entry=it},modifier=Modifier.fillMaxWidth(),label={Text("New practice subtitle")},singleLine=true)
                                    Button(onClick={
                                        val edited=cue.copy(start="0",end=minOf(2000L,durationMs ?: 2000L).toString(),text=entry.trim())
                                        if (edited.validSegment()!=null && edited.text!=cue.text && edited.text!="Replace this practice caption") {
                                            onEditSegment(0,edited);onSave();keyboard?.hide()
                                            guide.session.record("analyst.subtitles-export","subtitle-edited")
                                        }
                                    },enabled=entry.isNotBlank() && entry.trim()!=cue.text && entry.trim()!="Replace this practice caption",modifier=Modifier.fillMaxWidth()){Text("SAVE CAPTION EDIT")}
                                }
                            } else Button(onClick=onExportSrt,modifier=Modifier.fillMaxWidth().walkthroughSpotlight("analyst.subtitles-export","Export subtitles","Save the actual edited SRT file. Continue unlocks only after writing the file.",BlueBright.toArgb())){Text("EXPORT PRACTICE SRT")}
                        }
                        ResultCard("EDIT SUBTITLES", "Changes here are applied to both SRT and WebVTT exports. Your original video remains unchanged. To add these captions to MANIFEST, export WebVTT, then upload the .vtt file in Studio when submitting the matching movie or episode.")
                    }
                }
            }
        }
        if (tab == "Edit" && transcription != null) {
            items(captionDrafts.size, key = { index -> "caption-$index" }) { index ->
                SavedCaptionEditor(index = index, caption = captionDrafts[index], onChange = { onEditSegment(index, it) })
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onExportSrt, modifier = Modifier.fillMaxWidth()) { Text("EXPORT EDITED SRT") }
                    OutlinedButton(onClick = onExportVtt, modifier = Modifier.fillMaxWidth()) { Text("EXPORT EDITED WEBVTT", color = BlueBright) }
                    OutlinedButton(onClick = onSave, enabled = canSaveEdits, modifier = Modifier.fillMaxWidth()) { Text("SAVE ALL EDITS") }
                }
            }
        }
        item {
            InfoCard("CREATOR APPROVAL REQUIRED", "Nothing is published automatically. You choose which reviewed results are sent back to MANIFEST Studio.")
        }
        item {
            OutlinedButton(
                onClick = onChooseVideo,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Blue)
            ) {
                Text("＋   SELECT VIDEO", color = BlueBright, fontWeight = FontWeight.Bold)
            }
        }
    }
    if (canSaveEdits) {
        Column(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.weight(1f)) { Text("↶ Undo", fontSize = 12.sp) }
                OutlinedButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.weight(1f)) { Text("↷ Redo", fontSize = 12.sp) }
                Button(onClick = onSave, modifier = Modifier.weight(1f)) { Text("Save", fontSize = 12.sp) }
            }
            Text(editSaveStatus, color = if (editSaveStatus.contains("failed", true) || editSaveStatus.startsWith("Fix") || editSaveStatus.startsWith("There are no")) Color(0xFFFF9B9B) else Muted, fontSize = 11.sp)
        }
    }
    }
}

@Composable
private fun SavedCaptionEditor(index: Int, caption: AnalystCaptionDraft, onChange: (AnalystCaptionDraft) -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(13.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text("CAPTION ${index + 1}", color = BlueBright, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = caption.start, onValueChange = { onChange(caption.copy(start = it.filter(Char::isDigit))) },
                modifier = Modifier.weight(1f), label = { Text("Start (ms)") }, singleLine = true)
            OutlinedTextField(value = caption.end, onValueChange = { onChange(caption.copy(end = it.filter(Char::isDigit))) },
                modifier = Modifier.weight(1f), label = { Text("End (ms)") }, singleLine = true)
        }
        OutlinedTextField(value = caption.text, onValueChange = { onChange(caption.copy(text = it)) },
            modifier = Modifier.fillMaxWidth(), label = { Text("Subtitle text") }, minLines = 2)
        if (caption.text.isBlank()) {
            Text("Empty caption saved as a draft; it will be skipped on export.", color = Muted, fontSize = 10.sp)
        } else if (caption.validSegment() == null) {
            Text("Draft saved. Enter valid timestamps with the end after the start before exporting.",
                color = Color(0xFFFF9B9B), fontSize = 10.sp)
        }
    }
}

@Composable
private fun ModelLibraryScreen(
    models: List<WhisperModelManager.ModelSpec>,
    installedIds: Set<String>,
    selectedModelId: String?,
    onSelectModel: (String) -> Unit,
    activeDownloadId: String?,
    progress: Float,
    error: String?,
    message: String?,
    onBack: () -> Unit,
    onDownload: (String) -> Unit,
    onCancel: () -> Unit,
    onDelete: (String) -> Unit
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("‹  BACK", color = BlueBright, fontWeight = FontWeight.Bold) }
                Spacer(Modifier.weight(1f))
                StatusPill("ON-DEVICE", "●")
            }
            ScreenHeading("MODEL LIBRARY", "Your AI. On your device.", "Choose and download a model once. Speech recognition then runs offline.")
        }
        item {
            InfoCard("PRIVATE MODEL STORAGE", "Models are stored in this app's private storage, separate from temporary video files. Deleting an analysis never deletes your downloaded models.")
        }
        if (message != null) { item { Text(message, color = BlueBright, fontSize = 12.sp) } }
        if (error != null) { item { Text(error, color = Color(0xFFFF9B9B), fontSize = 12.sp, lineHeight = 17.sp) } }
        items(models.size) { index ->
            val model = models[index]
            val installed = model.id in installedIds
            val downloading = activeDownloadId == model.id
            Column(
                Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(17.dp))
                    .border(1.dp, if (installed) Blue else Line, RoundedCornerShape(17.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(model.displayName, color = White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(model.description, color = Muted, fontSize = 11.sp)
                    }
                    StatusPill(if (installed) "INSTALLED" else if (downloading) "DOWNLOADING" else "AVAILABLE", if (installed) "✓" else "◌")
                }
                Text(
                    if (model.id.contains("tiny")) "Best starting point for lower-storage devices." else "A larger multilingual model; needs more storage and memory.",
                    color = Muted, fontSize = 11.sp, lineHeight = 16.sp
                )
                if (installed) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (selectedModelId == model.id) "Selected for analysis" else "Use this model for analysis", color = if (selectedModelId == model.id) BlueBright else Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                        if (selectedModelId != model.id) TextButton(onClick = { onSelectModel(model.id) }) { Text("SELECT", color = BlueBright, fontWeight = FontWeight.Bold) }
                    }
                }
                if (downloading) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                        color = Blue,
                        trackColor = Color(0xFF1D2B3E)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text((progress * 100).toInt().toString() + "% downloaded", color = BlueBright, fontSize = 11.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = onCancel) { Text("PAUSE", color = Color(0xFFFFC66D), fontWeight = FontWeight.Bold) }
                    }
                } else if (installed) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Ready for offline speech recognition", color = BlueBright, fontSize = 11.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onDelete(model.id) }) { Text("REMOVE", color = Color(0xFFFF9B9B), fontWeight = FontWeight.Bold) }
                    }
                } else {
                    Button(
                        onClick = { onDownload(model.id) },
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Blue),
                        enabled = activeDownloadId == null
                    ) {
                        Text("DOWNLOAD MODEL", color = Color.White, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.7.sp)
                    }
                }
            }
        }
        item {
            Text("Downloads use your internet connection only when you tap Download. There is no paid API, no video upload, and no automatic cloud fallback.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
        }
    }
}

private fun formatSubtitleTime(ms: Long): String {
    val totalSeconds = ms / 1000
    return "%02d:%02d:%02d".format(totalSeconds / 3600, (totalSeconds % 3600) / 60, totalSeconds % 60)
}

@Composable
private fun ScreenHeading(eyebrow: String, title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(eyebrow, color = BlueBright, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.8.sp)
        Text(title, color = White, fontSize = 27.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 31.sp)
        Text(subtitle, color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun StatusPill(label: String, mark: String) {
    Row(
        Modifier.background(Color(0xFF10233A), CircleShape).padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(mark, color = BlueBright, fontSize = 10.sp)
        Spacer(Modifier.width(6.dp))
        Text(label, color = BlueBright, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
    }
}

@Composable
private fun FeatureCard(symbol: String, title: String, subtitle: String, modifier: Modifier = Modifier) {
    Column(
        modifier.background(Panel, RoundedCornerShape(17.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(symbol, color = BlueBright, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text(title, color = White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.6.sp)
        Text(subtitle, color = Muted, fontSize = 10.sp, lineHeight = 14.sp)
    }
}

@Composable
private fun EmptyCard(title: String, subtitle: String) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).padding(17.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(title, color = White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Text(subtitle, color = Muted, fontSize = 11.sp)
    }
}

@Composable
private fun StageRow(number: String, title: String, detail: String, status: String, elapsedMs: Long? = null) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(37.dp).background(Color(0xFF14263C), RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
            Text(number, color = BlueBright, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = Muted, fontSize = 10.sp)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.widthIn(min = 38.dp)) {
            if (elapsedMs != null) {
                Text(formatAnalysisDuration(elapsedMs),
                    color = if (status == "DONE") Color(0xFF35D07F) else Color(0xFFFFC247),
                    fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
            when (status) {
                "DONE" -> Box(
                    Modifier.size(25.dp).background(Color(0xFF123D2B), CircleShape),
                    contentAlignment = Alignment.Center
                ) { Text("✓", color = Color(0xFF35D07F), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold) }
                "RUNNING", "CANCELLING" -> CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    color = Color(0xFFFFC247),
                    strokeWidth = 2.5.dp
                )
                "STOPPED" -> Text("STOPPED", color = Muted, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                else -> Box(Modifier.size(9.dp).background(Color(0xFF526176), CircleShape))
            }
        }
    }
    HorizontalDivider(color = Line, thickness = 0.7.dp)
}

@Composable
private fun InfoCard(title: String, body: String) {
    Row(
        Modifier.fillMaxWidth().background(Color(0xFF0D2035), RoundedCornerShape(15.dp)).padding(15.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text("✦", color = BlueBright, fontSize = 18.sp)
        Spacer(Modifier.width(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = BlueBright, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.8.sp)
            Text(body, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
private fun ResultCard(title: String, body: String) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(15.dp))
            .border(1.dp, Line, RoundedCornerShape(15.dp)).padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(title, color = BlueBright, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
        Text(body, color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
    }
}


private fun postModelDownloadNotification(
    context: android.content.Context,
    modelName: String,
    downloadedBytes: Long,
    totalBytes: Long,
    stage: String = "Downloading",
    completed: Boolean = false,
    ongoing: Boolean = true
) {
    if (Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return

    val manager = context.getSystemService(NotificationManager::class.java)
    val channelId = "model_downloads"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        manager.getNotificationChannel(channelId) == null) {
        manager.createNotificationChannel(
            NotificationChannel(channelId, "AI model downloads", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress and completion for user-requested on-device AI model downloads"
            }
        )
    }

    val intent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
    }
    val pendingIntent = PendingIntent.getActivity(
        context, 4101, intent,
        PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
    )
    val percent = if (totalBytes > 0L) ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
    val downloadedMb = downloadedBytes / (1024L * 1024L)
    val totalMb = totalBytes / (1024L * 1024L)
    val detail = when {
        completed -> "Verified and ready for offline use"
        totalBytes > 0L -> "$stage · $downloadedMb MB of $totalMb MB"
        else -> stage
    }
    val builder = NotificationCompat.Builder(context, channelId)
        .setSmallIcon(if (completed) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_download)
        .setContentTitle(if (completed) "$modelName downloaded" else modelName)
        .setContentText(detail)
        .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
        .setContentIntent(pendingIntent)
        .setOnlyAlertOnce(true)
        .setOngoing(ongoing && !completed)
        .setAutoCancel(completed || !ongoing)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)

    if (totalBytes > 0L && !completed) builder.setProgress(100, percent, false)
    if (completed) builder.setProgress(0, 0, false)
    runCatching { NotificationManagerCompat.from(context).notify(4101, builder.build()) }
}


// Optional feature practice now uses a decor-level spotlight around the actual control.
@Composable
private fun GuidedFeature(id: String, title: String, detail: String, instruction: String, token: String?, control: @Composable (Modifier) -> Unit) {
    val context = LocalContext.current
    val root = androidx.compose.ui.platform.LocalView.current.rootView as? android.view.ViewGroup
    val prefs = remember(context) { context.getSharedPreferences("oaflix_feature_hints_v1", android.content.Context.MODE_PRIVATE) }
    var expanded by remember(id) { mutableStateOf(!prefs.getBoolean(id, false)) }
    var practising by remember(id) { mutableStateOf(false) }
    var done by remember(id) { mutableStateOf(false) }
    var baseline by remember(id) { mutableStateOf<String?>(null) }
    var target by remember(id) { mutableStateOf<android.graphics.RectF?>(null) }
    var spotlight by remember(id) { mutableStateOf<FeatureSpotlight?>(null) }
    LaunchedEffect(id) { if (!prefs.getBoolean(id, false)) prefs.edit().putBoolean(id, true).apply() }
    DisposableEffect(practising, root, title, instruction) {
        if (practising && root != null) {
            val overlay = FeatureSpotlight(root, { target }, title, instruction, BlueBright.toArgb()) {
                practising = false
            }
            overlay.install()
            spotlight = overlay
            onDispose { overlay.remove(); spotlight = null }
        } else onDispose {}
    }
    LaunchedEffect(token, practising) {
        if (practising && token != null && token != baseline) {
            done = true
            spotlight?.finishAction()
        }
    }
    LaunchedEffect(spotlight, done) { if (done) spotlight?.finishAction() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = BlueBright, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { expanded = !expanded; if (!expanded) practising = false }) { Text(if (expanded) "Hide help" else "Help", color = BlueBright, fontSize = 12.sp) }
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(detail, color = White, fontSize = 12.sp)
                if (done) Text("Action completed.", color = BlueBright, fontSize = 12.sp)
                TextButton(onClick = { baseline = token; done = false; practising = true }, enabled = root != null && target != null) { Text("Try it", color = BlueBright) }
            }
        }
        control(Modifier.onGloballyPositioned { coordinates ->
            val rect = coordinates.boundsInWindow()
            target = android.graphics.RectF(rect.left, rect.top, rect.right, rect.bottom)
        })
    }
}

@Composable
private fun GuidanceTopics(topics: List<Triple<String, String, String>>, open: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Help Centre", color = White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text("Find feature explanations and open the feature when you need it.", color = Muted, fontSize = 12.sp)
        OutlinedButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) { Text(if (expanded) "Hide help topics" else "Browse help topics") }
        if (expanded) topics.forEach { (title, detail, destination) ->
            Text(title, color = BlueBright, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(detail, color = White, fontSize = 12.sp)
            TextButton(onClick = { open(destination) }) { Text("Open feature", color = BlueBright) }
        }
    }
}
