package com.devlyon.oaflixanalyst

/** The initial welcome is independent of feature-version walkthrough records. */
internal data class FirstRunProgress(
    var stage: Int = 1,
    var xOpened: Boolean = false,
    var permissionsReviewed: Boolean = false,
    var settingsReviewed: Boolean = false,
    var tutorialStarted: Boolean = false,
    var xUnavailable: Boolean = false,
) {
    val finished get() = stage == 6
    val blocksApp get() = !finished && !(stage == 4 && tutorialStarted)

    fun advance(): Boolean {
        val eligible = when (stage) {
            1 -> xOpened || xUnavailable
            2 -> permissionsReviewed
            3 -> settingsReviewed
            5 -> true
            else -> false
        }
        if (eligible) stage++
        return eligible
    }

    fun startTutorial(): Boolean {
        if (stage != 4 || tutorialStarted) return false
        tutorialStarted = true
        return true
    }

    fun tutorialFinished(): Boolean {
        if (stage != 4 || !tutorialStarted) return false
        stage = 5
        return true
    }
}
