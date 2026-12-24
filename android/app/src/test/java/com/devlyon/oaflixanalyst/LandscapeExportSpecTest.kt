package com.devlyon.oaflixanalyst

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LandscapeExportSpecTest {
    @Test fun orientationTargetsAreExactAndOpposite() {
        assertTrue(VideoOrientation.LANDSCAPE.width == 1280)
        assertTrue(VideoOrientation.LANDSCAPE.height == 720)
        assertTrue(VideoOrientation.PORTRAIT.width == 720)
        assertTrue(VideoOrientation.PORTRAIT.height == 1280)
        assertTrue(VideoOrientation.LANDSCAPE.width == VideoOrientation.PORTRAIT.height)
        assertTrue(VideoOrientation.LANDSCAPE.height == VideoOrientation.PORTRAIT.width)
    }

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


    @Test fun compressionBitrateTargetsStayWithinQualityAndSizeBudgets() {
        val originalBytes = 200L * 1024L * 1024L
        val durationMs = 10L * 60L * 1000L
        val light = VideoCompressionSpec.targetVideoBitrate(originalBytes, durationMs, VideoCompressionPreset.LIGHT)
        val balanced = VideoCompressionSpec.targetVideoBitrate(originalBytes, durationMs, VideoCompressionPreset.BALANCED)
        val strong = VideoCompressionSpec.targetVideoBitrate(originalBytes, durationMs, VideoCompressionPreset.STRONG)
        assertTrue(light >= balanced)
        assertTrue(balanced >= strong)
        assertTrue(balanced < 700_000)
        assertTrue(VideoCompressionPreset.LIGHT.targetMegabytes <= 45)
        assertTrue(VideoCompressionPreset.BALANCED.targetMegabytes <= 45)
        assertTrue(VideoCompressionPreset.STRONG.targetMegabytes <= 45)
        assertTrue(VideoCompressionPreset.LIGHT.targetMegabytes == 43)
        assertTrue(VideoCompressionPreset.BALANCED.targetMegabytes == 42)
        assertTrue(strong < balanced)
    }

    @Test fun compressionSavedPercentageReflectsActualOutputSize() {
        assertTrue(VideoCompressionSpec.savedPercent(200L, 50L) == 75)
        assertTrue(VideoCompressionSpec.savedPercent(200L, 200L) == 0)
    }

    @Test fun rejectsLostAudioTruncatedVideoOrEmptyVideo() {
        assertFalse(LandscapeExportSpec.retainsMedia(10_000_000, true, 10_000_000, false))
        assertFalse(LandscapeExportSpec.retainsMedia(10_000_000, true, 8_000_000, true))
        assertFalse(LandscapeExportSpec.retainsMedia(-1, false, 0, false))
    }
}
