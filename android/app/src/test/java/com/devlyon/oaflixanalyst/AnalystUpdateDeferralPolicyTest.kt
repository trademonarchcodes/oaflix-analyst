package com.devlyon.oaflixanalyst

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalystUpdateDeferralPolicyTest {
    @Test fun fewerThanThreeDeferralsStayOptional() {
        for (count in 0..2) assertFalse(AnalystUpdateDeferralPolicy.requiresMandatoryUpdate(count, "0.1.66", "0.1.67"))
    }
    @Test fun sameDeferredVersionStaysOptional() = assertFalse(AnalystUpdateDeferralPolicy.requiresMandatoryUpdate(3, "0.1.67", "0.1.67"))
    @Test fun nextVersionIsMandatoryAfterThreeDeferrals() = assertTrue(AnalystUpdateDeferralPolicy.requiresMandatoryUpdate(3, "0.1.67", "0.1.68"))
    @Test fun blankPreviousVersionDoesNotForce() {
        assertFalse(AnalystUpdateDeferralPolicy.requiresMandatoryUpdate(3, null, "0.1.68"))
        assertFalse(AnalystUpdateDeferralPolicy.requiresMandatoryUpdate(3, "", "0.1.68"))
    }
}
