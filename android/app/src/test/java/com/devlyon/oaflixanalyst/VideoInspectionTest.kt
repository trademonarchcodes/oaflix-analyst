package com.devlyon.oaflixanalyst

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class VideoInspectionTest {
    @Test fun longMovieDurationUsesLongAndMilliseconds() {
        val result = inspectionFromTrack("video/mp4", 1920, 1080, 7_200_000_000L, 0)
        assertEquals(7_200_000L, result.durationMs)
        assertTrue(result.isLandscape)
    }

    @Test fun negativeRotationSwapsDimensions() {
        val result = inspectionFromTrack("video/mp4", 1920, 1080, 1_000_000L, -90)
        assertEquals(270, result.rotationDegrees)
        assertEquals(1080, result.width)
        assertEquals(1920, result.height)
        assertTrue(result.isPortrait)
    }

    @Test(expected = IOException::class)
    fun missingDurationIsAnError() {
        inspectionFromTrack("video/mp4", 1920, 1080, 0L, 0)
    }

    @Test(expected = IOException::class)
    fun invalidResolutionIsAnError() {
        inspectionFromTrack("video/mp4", 0, 1080, 1_000_000L, 0)
    }
}
