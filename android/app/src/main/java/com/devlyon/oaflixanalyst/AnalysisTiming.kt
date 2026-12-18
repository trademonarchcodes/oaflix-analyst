package com.devlyon.oaflixanalyst

import java.util.Locale

/** Stable phase identifiers, independent of progress percentages or display text. */
enum class AnalysisPhase {
    PREPARATION, SPEECH, SCENES, VISUAL, STORY
}

/**
 * Immutable, job-owned timing state. All timestamps are from
 * SystemClock.elapsedRealtime() (time since boot, including deep sleep).
 *
 * A running snapshot can be rendered by any Activity or notification using the
 * current monotonic time. A terminal snapshot is frozen at its end timestamp.
 * An interrupted process freezes at its last durable checkpoint, never at the
 * time that the user happens to reopen the app.
 */
data class AnalysisTiming(
    val startedAtMs: Long,
    val checkpointAtMs: Long,
    val activePhase: AnalysisPhase?,
    val phaseStartedAtMs: Long?,
    val completedPhaseMs: Map<AnalysisPhase, Long> = emptyMap(),
    val finishedAtMs: Long? = null
) {
    private fun effectiveTime(nowMs: Long): Long =
        finishedAtMs ?: maxOf(nowMs, checkpointAtMs, startedAtMs)

    fun totalElapsedMs(nowMs: Long): Long =
        (effectiveTime(nowMs) - startedAtMs).coerceAtLeast(0L)

    fun phaseElapsedMs(phase: AnalysisPhase, nowMs: Long): Long? {
        val previous = completedPhaseMs[phase]
        val phaseStart = phaseStartedAtMs
        return if (activePhase == phase && phaseStart != null) {
            (previous ?: 0L) + (effectiveTime(nowMs) - phaseStart).coerceAtLeast(0L)
        } else {
            previous
        }
    }

    /** Refresh the recovery point without resetting any stage or total timer. */
    fun checkpoint(nowMs: Long): AnalysisTiming =
        if (finishedAtMs != null) this else copy(checkpointAtMs = effectiveTime(nowMs))

    /** Close the previous phase exactly once; repeated messages don't reset it. */
    fun enterPhase(phase: AnalysisPhase, nowMs: Long): AnalysisTiming {
        if (finishedAtMs != null) return this
        val now = effectiveTime(nowMs)
        if (activePhase == phase) return checkpoint(now)
        val completed = activePhase?.let { previous ->
            completedPhaseMs + (previous to (phaseElapsedMs(previous, now) ?: 0L))
        } ?: completedPhaseMs
        return copy(
            checkpointAtMs = now,
            activePhase = phase,
            phaseStartedAtMs = now,
            completedPhaseMs = completed
        )
    }

    /** Cancellation/failure retain partial stage time; success completes it. */
    fun finish(nowMs: Long, succeeded: Boolean): AnalysisTiming {
        if (finishedAtMs != null) return this
        val end = effectiveTime(nowMs)
        val completed = if (succeeded && activePhase != null) {
            completedPhaseMs + (activePhase to (phaseElapsedMs(activePhase, end) ?: 0L))
        } else completedPhaseMs
        return copy(
            checkpointAtMs = end,
            finishedAtMs = end,
            activePhase = if (succeeded) null else activePhase,
            phaseStartedAtMs = if (succeeded) null else phaseStartedAtMs,
            completedPhaseMs = completed
        )
    }

    /** Never count the time after an interrupted process, even across reboot. */
    fun interrupted(): AnalysisTiming = finish(checkpointAtMs, succeeded = false)

    companion object {
        fun start(nowMs: Long): AnalysisTiming = AnalysisTiming(
            startedAtMs = nowMs,
            checkpointAtMs = nowMs,
            activePhase = AnalysisPhase.PREPARATION,
            phaseStartedAtMs = nowMs
        )
    }
}

internal fun formatAnalysisDuration(elapsedMs: Long): String {
    val seconds = elapsedMs.coerceAtLeast(0L) / 1000L
    val hours = seconds / 3600L
    val minutes = (seconds % 3600L) / 60L
    return if (hours > 0L) String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds % 60L)
    else String.format(Locale.ROOT, "%02d:%02d", minutes, seconds % 60L)
}
