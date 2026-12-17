package com.devlyon.oaflixanalyst

/** Pure repeated-deferral rule, kept independent of Android APIs for unit testing. */
object AnalystUpdateDeferralPolicy {
    fun requiresMandatoryUpdate(deferCount: Int, lastDeferredVersion: String?, availableVersion: String): Boolean =
        deferCount >= 3 && !lastDeferredVersion.isNullOrBlank() && lastDeferredVersion != availableVersion
}
