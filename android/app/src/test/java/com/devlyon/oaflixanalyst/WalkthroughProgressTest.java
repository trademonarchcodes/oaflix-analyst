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
    @Test public void persistedCompletionSurvivesRestartButPartialMediaEvidenceDoesNot() {
        List<WalkthroughProgress.Step> steps=Arrays.asList(new WalkthroughProgress.Step("first","opened"),new WalkthroughProgress.Step("media","loaded","exported"));
        Set<String> saved=new HashSet<>();
        WalkthroughProgress progress=new WalkthroughProgress(steps,false,Collections.emptySet(),Collections.emptySet(),state->{saved.clear();saved.addAll(state.completedIds());});
        assertTrue(progress.record("first","opened"));
        assertTrue(progress.advance());
        assertTrue(progress.record("media","loaded"));
        assertTrue(progress.hasEvidence("loaded"));
        WalkthroughProgress restored=new WalkthroughProgress(steps,false,saved,Collections.emptySet(),state->{});
        assertEquals("media",restored.current().id);
        assertFalse(restored.hasEvidence("loaded"));
        assertTrue(restored.record("media","exported"));
        assertFalse(restored.advance());
        assertTrue(restored.record("media","loaded"));
        assertTrue(restored.advance());
    }
}
