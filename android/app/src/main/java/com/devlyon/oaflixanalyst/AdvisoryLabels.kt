package com.devlyon.oaflixanalyst

import java.util.Locale

/** Displays only distinct single-word viewer-guidance labels, without explanatory text. */
internal object AdvisoryLabels {
    private val word = Regex("[\\p{L}]+(?:-[\\p{L}]+)?")
    fun normalise(values: List<String>): List<String> = values.asSequence()
        .map { it.trim() }
        .filter { it.length <= 40 && word.matches(it) && !it.equals("Unverified", ignoreCase = true) }
        .map { it.lowercase(Locale.ROOT) }
        .distinct()
        .take(5)
        .map { it.replaceFirstChar { c -> c.titlecase(Locale.ROOT) } }
        .toList()

    fun format(values: List<String>): String = normalise(values).joinToString(", ").ifBlank { "Unverified" }
}
