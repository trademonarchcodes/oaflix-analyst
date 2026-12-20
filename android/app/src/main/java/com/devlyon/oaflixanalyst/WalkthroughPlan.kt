package com.devlyon.oaflixanalyst

internal val analystWalkthroughSteps = listOf(
    WalkthroughProgress.Step("analyst.dashboard","workspace-opened"),
    WalkthroughProgress.Step("analyst.sample","sample-ready"),
    WalkthroughProgress.Step("analyst.prepare","validation-reviewed"),
    WalkthroughProgress.Step("analyst.analyze","analysis-started"),
    WalkthroughProgress.Step("analyst.progress","analysis-completed"),
    WalkthroughProgress.Step("analyst.review","review-opened"),
    WalkthroughProgress.Step("analyst.shorts-scenes","scenes-opened","short-exported"),
    WalkthroughProgress.Step("analyst.subtitles-export","subtitle-edited","result-exported")
)
internal const val PRACTICE_MODEL = "practice-manual-caption"

/** A saved step may outlive the temporary media. Never route to an empty results
 * screen, and never let a completed foreground scan jump past its Continue. */
internal enum class PracticePage { HOME, ANALYSIS, RESULTS }
internal fun practicePage(step: String?, actionComplete: Boolean, resultsReady: Boolean): PracticePage? =
    when (step) {
        null -> null
        "analyst.dashboard" -> if (actionComplete) PracticePage.ANALYSIS else PracticePage.HOME
        "analyst.review" -> if (resultsReady && actionComplete) PracticePage.RESULTS else PracticePage.ANALYSIS
        "analyst.shorts-scenes", "analyst.subtitles-export" -> if (resultsReady) PracticePage.RESULTS else PracticePage.ANALYSIS
        else -> PracticePage.ANALYSIS
    }
