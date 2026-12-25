package dev.noteschat.core

import kotlin.math.ln

/** In-memory keyword ranking. */
object NoteSearch {
    private val word = Regex("[\\p{L}\\p{M}\\p{N}]+")
    private val stop = ("a an the is are was were be been am i me my mine we our you your it its of to in on at for " +
        "and or but with from by as that this these those do does did have has had what when where who which how " +
        "why can could should would will shall please note notes add save remember tell show about any all " +
        "delete remove change update edit " +
        "hai hain tha thi the ho hoga ka ki ke ko se me mein main par pe aur ya bhi to toh na nahi kya kab kahan kaun kaise " +
        "kyun ye yeh wo woh is us mera meri mere mujhe hum apna karo karna kar do dena batao likho " +
        "है हैं था थी थे हो का की के को से में मैं पर पे और या भी तो ना नहीं क्या कब कहाँ कौन कैसे ये यह वो वह मेरा मेरी मेरे मुझे").split(" ").toSet()

    fun tokens(text: String): List<String> =
        word.findAll(text.lowercase()).map { it.value }.filter { it !in stop }.toList()

    fun search(notes: List<Note>, query: String, limit: Int): List<Note> {
        val terms = tokens(query).distinct()
        if (terms.isEmpty()) return emptyList()
        val docs = notes.map { Triple(it, it.titleWords, it.bodyWords) }
        val weight = terms.associateWith { t ->
            val hits = docs.count { (_, title, body) -> title.any { same(t, it) } || body.any { same(t, it) } }
            ln(1.0 + notes.size.toDouble() / (1 + hits)) + 0.1
        }
        return docs.map { (note, title, body) ->
            note to terms.sumOf { t ->
                val w = weight.getValue(t)
                (if (title.any { same(t, it) }) 2 * w else 0.0) + (if (body.any { same(t, it) }) w else 0.0)
            }
        }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Note, Double>> { it.second }.thenByDescending { it.first.updatedAt })
            .take(limit)
            .map { it.first }
    }

    /** Notes whose whole title appears in [text]. */
    fun namedIn(notes: List<Note>, text: String): List<Note> {
        val words = tokens(text).toSet()
        return if (words.isEmpty()) emptyList()
        else notes.filter { note -> note.titleWords.isNotEmpty() && note.titleWords.all { t -> words.any { same(t, it) } } }
    }

    /** How many of the meaningful words of a [rule] also appear in [other], from 0 to 1. */
    fun covered(rule: String, other: String): Double {
        val words = tokens(rule).toSet() - filler
        val others = tokens(other)
        return if (words.isEmpty()) 0.0 else words.count { w -> others.any { same(w, it) } }.toDouble() / words.size
    }

    fun sentences(text: String): List<String> = text.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }

    /** Sentences of [old] that seem to have no counterpart in [new]. A hint for the user, not proof. */
    fun maybeLost(old: String, new: String): List<String> =
        old.lines().flatMap(::sentences).map { it.trim() }
            .filter { (tokens(it).toSet() - filler).isNotEmpty() && covered(it, new) < 0.5 }

    private val filler = "now go goes put putting stop not don t longer never any more anymore keep always them there too also saving".split(" ").toSet()

    /** Equal, or one is a prefix of the other (meeting/meetings), for words of four letters or more. */
    private fun same(a: String, b: String): Boolean =
        a == b || (a.length >= 4 && b.length >= 4 && (a.startsWith(b) || b.startsWith(a)))
}
