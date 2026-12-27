package dev.noteschat.core

/** Finds numbers that the model has changed. A wrong digit in a phone number or a date does harm without being noticed. */
object Numbers {
    private val digits = Regex("\\d+")

    fun of(text: String): List<String> = digits.findAll(text).map { it.value }.toList()

    private fun plain(number: String) = number.trimStart('0').ifEmpty { "0" }

    /** The numbers in [text] that are in none of the [sources]. */
    fun unknown(text: String, sources: Collection<String>): List<String> {
        val found = of(text).ifEmpty { return emptyList() }
        val known = sources.flatMapTo(HashSet()) { of(it).map(::plain) }
        return found.filter { plain(it) !in known }
    }

    /** The part of the user's [words] that says the same as [line], with the right numbers. Null if there is none. */
    fun original(line: String, words: List<String>): String? {
        val parts = words.flatMap { w -> w.split("\n").flatMap(NoteSearch::sentences) + w.replace("\n", " ") }.map(String::trim).filter { it.isNotEmpty() }.distinct()
        // The digits are what is wrong, so only the other words are compared.
        val wanted = digits.replace(line, " ")
        return parts.map { it to NoteSearch.covered(wanted, it) }.filter { it.second >= 0.5 }
            .minWithOrNull(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first.length })?.first
    }
}
