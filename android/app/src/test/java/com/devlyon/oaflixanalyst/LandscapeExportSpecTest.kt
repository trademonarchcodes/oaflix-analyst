package com.devlyon.oaflixanalyst

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LandscapeExportSpecTest {
    @Test fun acceptsLandscapeAndCorrectRotation() {
        assertTrue(LandscapeExportSpec.hasExpectedSize(1280, 720, 0))
        assertTrue(LandscapeExportSpec.hasExpectedSize(720, 1280, 90))
        assertTrue(LandscapeExportSpec.hasExpectedSize(720, 1280, 270))
    }

    @Test fun rejectsPortraitAndUnintendedDimensions() {
        assertFalse(LandscapeExportSpec.hasExpectedSize(720, 1280, 0))
        assertFalse(LandscapeExportSpec.hasExpectedSize(1280, 720, 90))
        assertFalse(LandscapeExportSpec.hasExpectedSize(1920, 1080, 0))
    }

    @Test fun allowsSilentSourceAndOrdinaryTimestampRounding() {
        assertTrue(LandscapeExportSpec.retainsMedia(10_000_000, true, 10_040_000, true))
        assertTrue(LandscapeExportSpec.retainsMedia(10_000_000, false, 10_000_000, false))
        assertTrue(LandscapeExportSpec.retainsMedia(-1, true, 10_000_000, true))
    }

    @Test fun rejectsLostAudioTruncatedVideoOrEmptyVideo() {
        assertFalse(LandscapeExportSpec.retainsMedia(10_000_000, true, 10_000_000, false))
        assertFalse(LandscapeExportSpec.retainsMedia(10_000_000, true, 8_000_000, true))
        assertFalse(LandscapeExportSpec.retainsMedia(-1, false, 0, false))
    }
}
