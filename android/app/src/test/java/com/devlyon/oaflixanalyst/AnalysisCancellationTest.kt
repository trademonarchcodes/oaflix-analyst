package com.devlyon.oaflixanalyst

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class AnalysisCancellationTest {
    @Test fun throwingNativeAbortDoesNotBreakCancellationState() {
        val cancellation = AnalysisCancellation()
        cancellation.attachNativeAbort { error("native abort failed") }
        cancellation.request()
        assertTrue(cancellation.isRequested)
        assertTrue(runCatching { cancellation.check() }.exceptionOrNull() is CancellationException)
    }

    @Test fun cancellationBeforeNativeStartupStillAborts() {
        val cancellation = AnalysisCancellation()
        var signals = 0
        cancellation.request()
        cancellation.attachNativeAbort { signals++ }
        cancellation.request()
        assertEquals(1, signals)
        assertTrue(cancellation.isRequested)
    }

    @Test fun cancellationSignalsActiveNativeInferenceExactlyOnce() {
        val cancellation = AnalysisCancellation()
        val signals = AtomicInteger()
        cancellation.attachNativeAbort { signals.incrementAndGet() }
        val finished = CountDownLatch(2)
        repeat(2) {
            thread {
                cancellation.request()
                finished.countDown()
            }
        }
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        assertEquals(1, signals.get())
        assertTrue(cancellation.isRequested)
    }

    @Test fun detachingBeforeCancellationDoesNotTouchFreedNativeFlag() {
        val cancellation = AnalysisCancellation()
        var signals = 0
        cancellation.attachNativeAbort { signals++ }
        cancellation.detachNativeAbort()
        cancellation.request()
        assertEquals(0, signals)
    }

    @Test(expected = CancellationException::class)
    fun cancellationStopsFurtherProcessing() {
        val cancellation = AnalysisCancellation()
        cancellation.request()
        cancellation.check()
    }

    @Test fun cancellingRemainsBusyUntilCleanupFinishes() {
        assertTrue(AnalysisRunPolicy.isBusy("running"))
        assertTrue(AnalysisRunPolicy.isBusy("cancelling"))
        assertFalse(AnalysisRunPolicy.isBusy("cancelled"))
        assertFalse(AnalysisRunPolicy.isBusy("completed"))
        assertFalse(AnalysisRunPolicy.isBusy("failed"))
    }

    @Test fun acceptedCancelWinsEvenIfInferenceReturnsResults() {
        assertEquals("cancelled", AnalysisRunPolicy.terminalStatus(true, true))
        assertEquals("cancelled", AnalysisRunPolicy.terminalStatus(true, false))
        assertEquals("completed", AnalysisRunPolicy.terminalStatus(false, true))
        assertEquals("failed", AnalysisRunPolicy.terminalStatus(false, false))
    }

    @Test fun orphanedRunIsRecoveredWithoutChangingFinishedResults() {
        assertEquals("cancelled", AnalysisRunPolicy.restoreAfterInterruption("running"))
        assertEquals("cancelled", AnalysisRunPolicy.restoreAfterInterruption("cancelling"))
        assertEquals("completed", AnalysisRunPolicy.restoreAfterInterruption("completed"))
        assertEquals("failed", AnalysisRunPolicy.restoreAfterInterruption("failed"))
    }
}
