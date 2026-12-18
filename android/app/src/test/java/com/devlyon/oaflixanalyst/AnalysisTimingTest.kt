package com.devlyon.oaflixanalyst

import org.junit.Assert.*
import org.junit.Test

class AnalysisTimingTest {
    @Test fun leavingAndReturningToScreenDoesNotResetTimer() {
        val timing = AnalysisTiming.start(1_000L).checkpoint(5_000L)
        assertEquals(4_000L, timing.totalElapsedMs(5_000L))
        // No UI tick occurs during the next minute; elapsed realtime includes it.
        val recreated = timing.copy()
        assertEquals(64_000L, recreated.totalElapsedMs(65_000L))
        assertEquals(64_000L, recreated.phaseElapsedMs(AnalysisPhase.PREPARATION, 65_000L))
    }

    @Test fun repeatedPhaseAndProgressMessagesDoNotRestartPhase() {
        val timing = AnalysisTiming.start(100L)
            .enterPhase(AnalysisPhase.PREPARATION, 10_100L)
            .checkpoint(20_100L)
            .enterPhase(AnalysisPhase.PREPARATION, 30_100L)
        assertEquals(100L, timing.phaseStartedAtMs)
        assertEquals(40_000L, timing.phaseElapsedMs(AnalysisPhase.PREPARATION, 40_100L))
    }

    @Test fun stageTransitionsWhileAppIsAwayPreserveExactCompletedDurations() {
        val timing = AnalysisTiming.start(1_000L)
            .enterPhase(AnalysisPhase.SPEECH, 11_000L)
            .enterPhase(AnalysisPhase.SCENES, 71_000L)
            .enterPhase(AnalysisPhase.VISUAL, 81_000L)
        assertEquals(AnalysisPhase.VISUAL, timing.activePhase)
        assertEquals(100_000L, timing.totalElapsedMs(101_000L))
        assertEquals(10_000L, timing.phaseElapsedMs(AnalysisPhase.PREPARATION, 101_000L))
        assertEquals(60_000L, timing.phaseElapsedMs(AnalysisPhase.SPEECH, 101_000L))
        assertEquals(10_000L, timing.phaseElapsedMs(AnalysisPhase.SCENES, 101_000L))
        assertEquals(20_000L, timing.phaseElapsedMs(AnalysisPhase.VISUAL, 101_000L))
        assertNull(timing.phaseElapsedMs(AnalysisPhase.STORY, 101_000L))
    }

    @Test fun completionFreezesTotalAndFinalPhaseEvenAfterReopen() {
        val done = AnalysisTiming.start(5_000L)
            .enterPhase(AnalysisPhase.STORY, 65_000L)
            .finish(95_000L, succeeded = true)
        assertEquals(90_000L, done.totalElapsedMs(900_000L))
        assertEquals(30_000L, done.phaseElapsedMs(AnalysisPhase.STORY, 900_000L))
        assertNull(done.activePhase)
        assertEquals(done, done.checkpoint(1_000_000L))
        assertEquals(done, done.finish(1_000_000L, succeeded = true))
        assertEquals(done, done.enterPhase(AnalysisPhase.SPEECH, 1_000_000L))
    }

    @Test fun cancellationCountsUntilCleanupFinishesAndPreservesPartialStage() {
        val cancelling = AnalysisTiming.start(1_000L)
            .enterPhase(AnalysisPhase.SPEECH, 11_000L)
            .checkpoint(31_000L) // cancel requested, resources still closing
        assertEquals(35_000L, cancelling.totalElapsedMs(36_000L))
        val cancelled = cancelling.finish(41_000L, succeeded = false)
        assertEquals(40_000L, cancelled.totalElapsedMs(500_000L))
        assertEquals(30_000L, cancelled.phaseElapsedMs(AnalysisPhase.SPEECH, 500_000L))
        assertEquals(AnalysisPhase.SPEECH, cancelled.activePhase)
        assertFalse(cancelled.completedPhaseMs.containsKey(AnalysisPhase.SPEECH))
        assertEquals(10_000L, cancelled.phaseElapsedMs(AnalysisPhase.PREPARATION, 500_000L))
    }

    @Test fun interruptedJobUsesLastDurableCheckpointNotTimeOfReopenOrReboot() {
        val saved = AnalysisTiming.start(60_000L)
            .enterPhase(AnalysisPhase.SPEECH, 70_000L)
            .checkpoint(95_000L)
        val recovered = saved.interrupted()
        assertEquals(35_000L, recovered.totalElapsedMs(500_000L))
        assertEquals(35_000L, recovered.totalElapsedMs(100L))
        assertEquals(25_000L, recovered.phaseElapsedMs(AnalysisPhase.SPEECH, 100L))
    }

    @Test fun newAnalysisStartsFromZeroAndClockCannotMoveBeforeLastCheckpoint() {
        val first = AnalysisTiming.start(1_000L).checkpoint(3_000L).finish(4_000L, true)
        val next = AnalysisTiming.start(10_000L)
        assertEquals(3_000L, first.totalElapsedMs(10_000L))
        assertEquals(0L, next.totalElapsedMs(10_000L))
        assertEquals(2_000L, next.checkpoint(12_000L).totalElapsedMs(11_000L))
        assertTrue(next.completedPhaseMs.isEmpty())
    }

    @Test fun formatsLongMovieAnalysesWithHoursMinutesAndSeconds() {
        assertEquals("00:00", formatAnalysisDuration(0))
        assertEquals("02:05", formatAnalysisDuration(125_000))
        assertEquals("01:01:02", formatAnalysisDuration(3_662_000))
    }
}
