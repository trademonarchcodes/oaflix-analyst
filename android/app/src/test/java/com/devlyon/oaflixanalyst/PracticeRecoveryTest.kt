package com.devlyon.oaflixanalyst

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PracticeRecoveryTest {
    @Test fun scanCompletionNeverJumpsPastProgress() {
        assertEquals(PracticePage.ANALYSIS, practicePage("analyst.analyze", true, true))
        assertEquals(PracticePage.ANALYSIS, practicePage("analyst.progress", true, true))
        assertEquals(PracticePage.ANALYSIS, practicePage("analyst.review", false, true))
        assertEquals(PracticePage.RESULTS, practicePage("analyst.review", true, true))
    }
    @Test fun lostSampleReturnsToRecoverableWorkspaceWithoutRepeatingCompletedIds() {
        for (step in listOf("analyst.review","analyst.shorts-scenes","analyst.subtitles-export")) {
            assertEquals(PracticePage.ANALYSIS, practicePage(step, false, false))
        }
        assertEquals(PracticePage.RESULTS, practicePage("analyst.shorts-scenes", false, true))
        assertEquals(PracticePage.RESULTS, practicePage("analyst.subtitles-export", false, true))
        assertNull(practicePage(null, false, false))
    }
}
