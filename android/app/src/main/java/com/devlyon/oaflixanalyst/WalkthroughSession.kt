package com.devlyon.oaflixanalyst

import android.content.Context

/** Stable per-account, per-role completion state. Evidence is intentionally
 * transient so an interrupted media or upload operation cannot be credited. */
internal class WalkthroughSession(context: Context, account: String, role: String, steps: List<WalkthroughProgress.Step>, skippable: Boolean, private val changed: () -> Unit) {
    private val preferences = context.getSharedPreferences("oaflix_walkthrough_v2", Context.MODE_PRIVATE)
    private val key = "$role:$account"
    val total = steps.size
    private val ids = steps.map { it.id }
    private val progress = WalkthroughProgress(steps, skippable,
        preferences.getStringSet("$key:completed", emptySet())?.toSet() ?: emptySet(),
        preferences.getStringSet("$key:skipped", emptySet())?.toSet() ?: emptySet()
    ) { state ->
        preferences.edit().putStringSet("$key:completed", state.completedIds()).putStringSet("$key:skipped", state.skippedIds()).apply()
    }
    val current: String? get() = progress.current()?.id
    val number: Int get() = current?.let { ids.indexOf(it) + 1 } ?: total
    val complete: Boolean get() = progress.canContinue()
    fun has(action: String): Boolean = progress.hasEvidence(action)
    fun record(step: String, action: String) { if (!progress.hasEvidence(action) && progress.record(step, action)) changed() }
    fun advance() { if (progress.advance()) changed() }
    fun skip() { if (progress.skipRemaining()) changed() }
    fun replay() { progress.replay(); changed() }
}
