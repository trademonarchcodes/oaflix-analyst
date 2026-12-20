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
