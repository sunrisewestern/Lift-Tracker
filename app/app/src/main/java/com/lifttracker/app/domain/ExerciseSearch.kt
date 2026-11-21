package com.lifttracker.app.domain

/**
 * Exercise search shared by the exercise library and the exercise pickers (add, replace, "another
 * name for…").
 *
 * The query is split into words and an exercise matches when every word appears somewhere in its
 * name, muscles, body part, equipment, dataset number or one of its other names (aliases), so
 * "press bench" and a name pasted with line breaks still find "Bench Press".
 */
object ExerciseSearch {
    private val lineBreaks = Regex("\\s*[\\r\\n]+\\s*")
    private val whitespace = Regex("\\s+")

    /** [raw] as one line: pasted line breaks become spaces, so the search box shows the whole text. */
    fun singleLine(raw: String): String = raw.replace(lineBreaks, " ")

    fun tokens(query: String): List<String> =
        query.trim().split(whitespace).filter { it.isNotEmpty() }.map { it.lowercase() }

    /**
     * The exercises in [exercises] that match [query], best first: names that start with the query,
     * then names that contain it, then other matches. [otherNames] gives an exercise's alias names.
     */
    fun filter(
        exercises: List<ExerciseDefinition>,
        query: String,
        otherNames: (ExerciseDefinition) -> List<String> = { emptyList() }
    ): List<ExerciseDefinition> {
        val words = tokens(query)
        if (words.isEmpty()) return exercises
        val phrase = words.joinToString(" ")
        return exercises
            .filter { def -> matches(def, words, otherNames(def)) }
            .sortedBy { def ->
                val title = def.title.lowercase()
                when {
                    title.startsWith(phrase) -> 0
                    title.contains(phrase) -> 1
                    else -> 2
                }
            }
    }

    fun matches(def: ExerciseDefinition, words: List<String>, otherNames: List<String> = emptyList()): Boolean {
        if (words.isEmpty()) return true
        val haystack = buildString {
            append(def.title).append('\n')
            append(def.targetMuscle).append('\n')
            append(def.bodyPart).append('\n')
            append(def.primaryMuscle.displayName).append('\n')
            def.secondaryMuscles.forEach { append(it.displayName).append('\n') }
            def.secondaryTargets.forEach { append(it).append('\n') }
            append(def.equipment.displayName).append('\n')
            append(def.datasetId).append('\n')
            otherNames.forEach { append(it).append('\n') }
        }.lowercase()
        return words.all { haystack.contains(it) }
    }
}
