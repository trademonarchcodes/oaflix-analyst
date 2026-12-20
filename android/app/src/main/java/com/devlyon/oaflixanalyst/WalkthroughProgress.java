package com.devlyon.oaflixanalyst;

import java.util.*;
import java.util.function.Consumer;

/** Platform-independent action gate. Persist snapshots under the signed-in account and role. */
public final class WalkthroughProgress {
    public static final class Step {
        public final String id;
        public final Set<String> required;
        public Step(String id, String... required) {
            this.id = Objects.requireNonNull(id);
            this.required = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(required)));
            if (this.required.isEmpty()) throw new IllegalArgumentException("Completion evidence required");
        }
    }
    private final List<Step> steps;
    private final boolean skippable;
    private final Set<String> completed;
    private final Set<String> skipped;
    private final Set<String> evidence = new LinkedHashSet<>();
    private final Consumer<WalkthroughProgress> persist;

    public WalkthroughProgress(List<Step> steps, boolean skippable, Set<String> completed, Set<String> skipped,
                               Consumer<WalkthroughProgress> persist) {
        this.steps = new ArrayList<>(steps);
        this.skippable = skippable;
        this.completed = new LinkedHashSet<>(completed);
        this.skipped = new LinkedHashSet<>(skipped);
        this.persist = persist;
        Set<String> ids = new HashSet<>();
        for (Step step : steps) if (!ids.add(step.id)) throw new IllegalArgumentException("Duplicate step");
    }
    public Step current() {
        for (Step step : steps) if (!completed.contains(step.id) && !(skippable && skipped.contains(step.id))) return step;
        return null;
    }
    public boolean isFinished() { return current() == null; }
    public Set<String> completedIds() { return Collections.unmodifiableSet(new LinkedHashSet<>(completed)); }
    public Set<String> skippedIds() { return Collections.unmodifiableSet(new LinkedHashSet<>(skipped)); }
    public boolean record(String stepId, String actualSuccessfulAction) {
        Step step = current();
        if (step == null || !step.id.equals(stepId) || !step.required.contains(actualSuccessfulAction)) return false;
        evidence.add(actualSuccessfulAction);
        return true;
    }
    public boolean hasEvidence(String action) { return evidence.contains(action); }
    public boolean canContinue() { Step step = current(); return step != null && evidence.containsAll(step.required); }
    public boolean advance() {
        if (!canContinue()) return false;
        completed.add(current().id);
        evidence.clear();
        persist.accept(this);
        return true;
    }
    public boolean skipRemaining() {
        if (!skippable || isFinished()) return false;
        for (Step step : steps) if (!completed.contains(step.id)) skipped.add(step.id);
        evidence.clear(); persist.accept(this); return true;
    }
    /** Explicit replay, never on a routine version change. */
    public void replay() {
        for (Step step : steps) { completed.remove(step.id); skipped.remove(step.id); }
        evidence.clear(); persist.accept(this);
    }
}
