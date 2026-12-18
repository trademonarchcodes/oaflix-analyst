package com.devlyon.oaflixanalyst

import org.junit.Assert.assertEquals
import org.junit.Test

class AdvisoryLabelsTest {
    @Test fun capsLabelsAndRemovesDuplicatesAndProse() {
        assertEquals(
            "Violence, Smoking, Profanity, Faith, Grief",
            AdvisoryLabels.format(listOf(" violence ", "VIOLENCE", "Possible drug references", "Smoking", "Profanity", "Faith", "Grief", "Romance"))
        )
    }

    @Test fun doesNotPadOrInventLabels() {
        assertEquals("Romance, Faith", AdvisoryLabels.format(listOf("Romance", "Faith")))
        assertEquals("Unverified", AdvisoryLabels.format(listOf("Review the full video.", "")))
        assertEquals("Self-harm", AdvisoryLabels.format(listOf("Self-harm")))
    }
}
