package com.devlyon.oaflixanalyst

/** Opening-scene trailer suggestions: timings alone cannot prove that a shot is spoiler-free. */
internal object TrailerScenePlan {
    data class Range(val startMs: Long, val endMs: Long)
    fun openingCutoff(durationMs: Long): Long = (durationMs * 0.35).toLong().coerceAtLeast(0L)
    fun suggest(durationMs: Long, sceneChanges: List<Long>): List<Range> {
        val cutoff = openingCutoff(durationMs)
        if (cutoff < 1200L) return emptyList()
        val boundaries = (listOf(0L) + sceneChanges.filter { it > 0L && it < cutoff } + listOf(cutoff)).distinct().sorted()
        val candidates = boundaries.zipWithNext().mapNotNull { (start, end) ->
            val stop = minOf(end, start + 6500L)
            if (stop - start >= 1200L) Range(start, stop) else null
        }
        if (candidates.isEmpty()) return listOf(Range(0L, minOf(cutoff, 6500L)))
        val count = minOf(7, candidates.size)
        if (count == 1) return candidates.take(1)
        return (0 until count).map { index -> candidates[index * (candidates.size - 1) / (count - 1)] }.distinct()
    }
}
