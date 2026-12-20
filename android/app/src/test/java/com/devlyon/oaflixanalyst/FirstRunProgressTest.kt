package com.devlyon.oaflixanalyst

import org.junit.Assert.*
import org.junit.Test

class FirstRunProgressTest {
    @Test fun stagesCannotBeBypassed() {
        val setup = FirstRunProgress()
        assertTrue(setup.blocksApp)
        assertFalse(setup.advance())
        setup.xOpened = true
        assertTrue(setup.advance())
        assertFalse(setup.advance())
        setup.permissionsReviewed = true
        assertTrue(setup.advance())
        setup.settingsReviewed = true
        assertTrue(setup.advance())
        assertFalse(setup.advance())
        assertFalse(setup.tutorialFinished())
        assertTrue(setup.startTutorial())
        assertFalse(setup.blocksApp)
        assertFalse(setup.advance())
        assertTrue(setup.tutorialFinished())
        assertTrue(setup.blocksApp)
        assertTrue(setup.advance())
        assertTrue(setup.finished)
        assertFalse(setup.blocksApp)
        assertFalse(setup.advance())
    }

    @Test fun resumesXAndTutorialAndDoesNotRequirePermissionGrant() {
        val x = FirstRunProgress(xOpened = true)
        assertTrue(x.advance())
        x.permissionsReviewed = true
        assertTrue(x.advance())
        val resumed = FirstRunProgress(stage = 4, tutorialStarted = true)
        assertFalse(resumed.blocksApp)
        assertTrue(resumed.tutorialFinished())
        assertEquals(5, resumed.stage)
        assertTrue(FirstRunProgress(stage = 6).finished)
    }
}
