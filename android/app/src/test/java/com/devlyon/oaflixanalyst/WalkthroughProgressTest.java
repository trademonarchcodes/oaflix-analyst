package com.devlyon.oaflixanalyst;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class WalkthroughProgressTest {
    @Test public void requiresAllEventsAndRejectsWrongStep() {
        WalkthroughProgress p = new WalkthroughProgress(Arrays.asList(new WalkthroughProgress.Step("play","playing","seek")), false, Collections.emptySet(), Collections.emptySet(), x -> {});
        assertFalse(p.advance()); assertFalse(p.record("other","playing")); assertFalse(p.record("play","tap"));
        assertTrue(p.record("play","playing")); assertFalse(p.canContinue()); assertTrue(p.record("play","seek"));
        assertTrue(p.advance()); assertTrue(p.isFinished());
    }
    @Test public void newIdsRemainAndMandatoryCannotSkip() {
        List<WalkthroughProgress.Step> steps = Arrays.asList(new WalkthroughProgress.Step("old","done"),new WalkthroughProgress.Step("new","done"));
        WalkthroughProgress p = new WalkthroughProgress(steps,false,Collections.singleton("old"),Collections.singleton("new"),x -> {});
        assertEquals("new",p.current().id); assertFalse(p.skipRemaining());
        WalkthroughProgress optional = new WalkthroughProgress(steps,true,Collections.singleton("old"),Collections.emptySet(),x -> {});
        assertTrue(optional.skipRemaining()); assertTrue(optional.isFinished()); optional.replay(); assertEquals("old",optional.current().id);
    }
}
