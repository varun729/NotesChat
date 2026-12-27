package dev.noteschat.core

/** Finds numbers that the model has changed. A wrong digit in a phone number or a date does harm without being noticed. */
object Numbers {
    private val digits = Regex("\\d+")

    /** "1,50,000" and "150000" are the same number. */
    private val comma = Regex("(?<=\\d),(?=\\d)")

    private val space = Regex("(?<=\\d)[ -](?=\\d)")
    private val spaced = Regex("\\d+(?:[ -]\\d+)*")

    fun of(text: String): List<String> = digits.findAll(comma.replace(text, "")).map { it.value }.toList()

    private fun plain(number: String) = number.trimStart('0').ifEmpty { "0" }

    private val words = listOf(
        "one ek एक", "two do दो", "three teen तीन", "four char chaar चार", "five paanch panch पांच पाँच", "six chhe chhah chah छह", "seven saat सात", "eight aath आठ",
        "nine nau नौ", "ten das दस", "eleven gyarah", "twelve barah dozen",
    ).flatMapIndexed { i, all -> all.split(" ").map { it to "${i + 1}" } }.toMap()

    /** Also numbers in words: "do kilo aata" may be saved as "2 kilo aata". */
    private fun said(text: String): List<String> = Regex("[\\p{L}\\p{M}]+").findAll(text.lowercase()).mapNotNull { words[it.value] }.toList()

    /** The numbers in [text] that are in none of the [sources]. */
    fun unknown(text: String, sources: Collection<String>): List<String> {
        if (of(text).isEmpty()) return emptyList()
        val known = sources.flatMapTo(HashSet()) { of(it).map(::plain) + said(it) }
        // A phone number may have lost its spaces, or got some.
        val joined by lazy { sources.flatMapTo(HashSet()) { of(it.replace(space, "")).map(::plain) } }
        val rest = spaced.replace(text) { m -> if (plain(m.value.replace(space, "")).let { it.length >= 6 && it in joined }) "" else m.value }
        return of(rest).filter { plain(it) !in known }
    }

    /** The part of the user's [words] that says the same as [line], with the right numbers. Null if there is none. */
    fun original(line: String, words: List<String>): String? {
        val parts = words.flatMap { w -> w.split("\n").flatMap(NoteSearch::sentences).flatMap { listOf(it) + it.split(Regex(",\\s+")) } + w.replace("\n", " ") }.map(String::trim).filter { it.isNotEmpty() }.distinct()
        // The digits are what is wrong, so only the other words are compared.
        val wanted = digits.replace(line, " ")
        return parts.map { it to NoteSearch.covered(wanted, it) }.filter { it.second >= 0.5 }
            .minWithOrNull(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first.length })?.first
    }
}
