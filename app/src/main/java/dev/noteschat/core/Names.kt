package dev.noteschat.core

/** Names that speech should be written with, such as those of the family. "Ishan" sounds right, but it may be Ishaan. */
object Names {
    const val MAX = 40
    private val capital = Regex("(?<![\\p{L}\\p{N}])\\p{Lu}[\\p{L}]{2,}")
    private val word = Regex("[\\p{L}]+")
    private val people = Regex("(?i)\\b(family|famil[a-z]* members?|names?|parivaa?r|people|contacts?|relatives|friends)\\b")
    private val relations = ("son daughter wife husband mother father mom mum mummy dad papa brother sister beta beti bhai behen " +
        "patni pati maa pita dada dadi nana nani uncle aunt aunty cousin friend family members member name names kids children").split(" ").toSet()

    /** The names the user typed, separated by commas or lines. */
    fun parse(text: String): List<String> = text.split(',', '\n', ';').map { it.trim() }.filter { it.length in 2..40 }.distinct()

    /** [own] names first, then capitalised words in the instructions and in notes about people. */
    fun known(own: List<String>, instructions: String, notes: List<Note>): List<String> =
        (own + found(instructions, notes)).distinctBy { it.lowercase() }.take(MAX)

    fun found(instructions: String, notes: List<Note>): List<String> {
        // The first word of a sentence is capitalised anyway, so there it says nothing.
        val inRules = instructions.lines().flatMap(NoteSearch::sentences)
            .flatMap { s -> capital.findAll(s).filter { it.range.first > 0 }.map { it.value } }
        val ofPeople = notes.filter { people.containsMatchIn(it.title) }
            .flatMap { note -> note.lines.flatMap { line -> capital.findAll(line).map { it.value } } }
        return (inRules + ofPeople).filter { it.lowercase() !in relations && NoteSearch.tokens(it).isNotEmpty() }
            .distinctBy { it.lowercase() }
    }

    /** Added to the request to write down speech. */
    fun hint(names: List<String>): String = if (names.isEmpty()) ""
    else " The speaker may mention these names. If you hear one of them, spell it like this: ${names.joinToString(", ")}."

    /** Replaces words that sound exactly like one of [names] by that name. */
    fun fix(text: String, names: List<String>): String {
        val single = names.filter { !it.contains(' ') }
        val exact = single.associateBy { it.lowercase() }
        val sounds = single.reversed().associateBy(::sound).filterKeys { it.length >= 3 }
        return word.replace(text) { m ->
            exact[m.value.lowercase()]
                // Without a capital it is more likely an ordinary word.
                ?: sounds[sound(m.value)].takeIf { m.value[0].isUpperCase() }
                ?: m.value
        }
    }

    /** Spellings of Indian names in Roman letters that sound the same get the same value. */
    internal fun sound(name: String): String = name.lowercase()
        .replace("ph", "f").replace("ee", "i").replace("ie", "i").replace("oo", "u").replace("ou", "u").replace("ck", "k")
        .replace(Regex("c(?!h)"), "k").replace("q", "k").replace("x", "ks").replace("w", "v").replace("y", "i").replace("z", "j")
        .replace(Regex("(?<=[bdfgjklpt])h"), "")
        .replace(Regex("(.)\\1+"), "$1")
}
