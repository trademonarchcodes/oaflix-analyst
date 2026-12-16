package com.devlyon.oaflixanalyst

import android.content.Context
import android.net.Uri
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Describes the selected source without copying, moving, or deleting it.
 * Width and height are normalised for the video's rotation metadata.
 */
data class VideoInspection(
    val mimeType: String?,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val rotationDegrees: Int
) {
    val isLandscape: Boolean get() = width > height
    val isPortrait: Boolean get() = height > width
    val isSquare: Boolean get() = width == height
}

object VideoInspector {
    fun inspect(context: Context, source: Uri): VideoInspection {
        val mimeType = context.contentResolver.getType(source)
        context.contentResolver.openFileDescriptor(source, "r")?.use { }
            ?: throw IOException("The selected video cannot be opened.")

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, source)
            val rawWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: throw IOException("Video width could not be read.")
            val rawHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: throw IOException("Video height could not be read.")
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: throw IOException("Video duration could not be read.")
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            val normalisedRotation = ((rotation % 360) + 360) % 360
            val swapsDimensions = normalisedRotation == 90 || normalisedRotation == 270
            return VideoInspection(
                mimeType = mimeType,
                width = if (swapsDimensions) rawHeight else rawWidth,
                height = if (swapsDimensions) rawWidth else rawHeight,
                durationMs = duration,
                rotationDegrees = normalisedRotation
            )
        } finally {
            retriever.release()
        }
    }
}

/**
 * Owns only temporary files created by Analyst. The original source is always
 * represented by its content Uri and is never copied into or deleted with this workspace.
 *
 * Call recoverAbandonedWork() when the app starts. It removes only children of
 * this app-private cache directory, allowing a later analysis after a crash.
 */
class AnalysisWorkspace(context: Context) {
    private val appContext = context.applicationContext
    private val cacheRoot = File(appContext.cacheDir, WORKSPACE_DIRECTORY).canonicalFile
    private var activeJob: WorkspaceJob? = null

    data class WorkspaceJob internal constructor(
        val id: String,
        val sourceUri: Uri,
        val temporaryDirectory: File
    )

    data class CleanupReport(val removedEntries: Int, val workspaceEmpty: Boolean)

    @Synchronized
    fun recoverAbandonedWork(): CleanupReport {
        activeJob = null
        ensureWorkspaceRoot()
        var removed = 0
        cacheRoot.listFiles()?.forEach { child ->
            if (isDirectChild(child)) {
                if (deleteOwnedEntry(child)) removed++
            }
        }
        return CleanupReport(removed, cacheRoot.listFiles().isNullOrEmpty())
    }

    @Synchronized
    @Throws(IOException::class)
    fun beginJob(sourceUri: Uri): WorkspaceJob {
        if (activeJob != null) {
            throw IllegalStateException("An analysis is already active. Finish or cancel it first.")
        }
        ensureWorkspaceRoot()
        if (!cacheRoot.listFiles().isNullOrEmpty()) {
            throw IllegalStateException("Temporary files from an earlier job must be cleaned before starting again.")
        }
        appContext.contentResolver.openFileDescriptor(sourceUri, "r")?.use { }
            ?: throw IOException("The original video is no longer accessible.")

        val id = UUID.randomUUID().toString()
        val jobDirectory = File(cacheRoot, "job-$id")
        if (!jobDirectory.mkdir()) throw IOException("Could not create a temporary analysis workspace.")
        val marker = File(jobDirectory, ".oaflix-analyst-owned")
        if (!marker.createNewFile()) {
            jobDirectory.delete()
            throw IOException("Could not initialise the temporary workspace.")
        }
        return WorkspaceJob(id, sourceUri, jobDirectory.canonicalFile).also { activeJob = it }
    }

    @Synchronized
    fun finishJob(job: WorkspaceJob): CleanupReport {
        val current = activeJob
        require(current?.id == job.id) { "This is not the active analysis job." }
        require(isDirectChild(job.temporaryDirectory)) { "Refusing to clean a directory outside the Analyst workspace." }
        activeJob = null
        deleteOwnedEntry(job.temporaryDirectory)
        return CleanupReport(1, cacheRoot.listFiles().isNullOrEmpty())
    }

    @Synchronized
    fun cancelJob(job: WorkspaceJob): CleanupReport = finishJob(job)

    private fun ensureWorkspaceRoot() {
        val appCache = appContext.cacheDir.canonicalFile
        if (!cacheRoot.path.startsWith(appCache.path + File.separator)) {
            throw SecurityException("Invalid temporary workspace path.")
        }
        if (!cacheRoot.exists() && !cacheRoot.mkdirs()) {
            throw IOException("Could not create the temporary workspace root.")
        }
        if (!cacheRoot.isDirectory) throw IOException("Temporary workspace path is not a directory.")
    }

    private fun isDirectChild(file: File): Boolean {
        val parent = file.absoluteFile.parentFile?.canonicalFile ?: return false
        return parent == cacheRoot && file.name.startsWith("job-")
    }

    private fun deleteOwnedEntry(file: File): Boolean {
        if (!isDirectChild(file)) return false
        // Canonical-path checks prevent following a symlink outside this workspace.
        val canonical = file.canonicalFile
        if (canonical.parentFile != cacheRoot) {
            return file.delete() // Delete the link itself, never its external target.
        }
        return deleteTreeWithoutFollowingLinks(file)
    }

    private fun deleteTreeWithoutFollowingLinks(file: File): Boolean {
        val canonical = file.canonicalFile
        // A symlink is unlinked, never traversed.
        if (canonical.path != file.absoluteFile.path) return file.delete()
        val rootPrefix = cacheRoot.path + File.separator
        if (canonical != cacheRoot && !canonical.path.startsWith(rootPrefix)) return false
        if (file.isDirectory) {
            file.listFiles()?.forEach { child -> deleteTreeWithoutFollowingLinks(child) }
        }
        return file.delete()
    }

    companion object {
        private const val WORKSPACE_DIRECTORY = "oaflix-analyst-work"
    }
}
