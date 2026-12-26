package dev.noteschat.core

/** Compares texts by meaning, so that "bank ko call karna hai" is close to "phone the bank". */
interface Meaning {
    /** How close [text] is to each of [lines], up to 1. NaN for a line that is not indexed yet. */
    fun scores(text: String, lines: List<String>): DoubleArray

    /** How close each of [texts] is to each other one. */
    fun compare(texts: List<String>, goOn: () -> Boolean = { true }): List<DoubleArray> = texts.map { scores(it, texts) }
}

/** Finds saved lines that say the same as a new one, or nearly the same. */
object Similar {
    data class Match(val note: Note, val line: LineRef, val text: String)

    // Chosen on 71 labelled pairs in English, Hindi and Hinglish, with EmbeddingGemma 2.
    private const val CLOSE = 0.91
    private const val CLOSE_WORD = 0.94
    private const val CLOSE_WITH_SHARED_WORDS = 0.85
    private const val RELATED = 0.86

    private val marker = Regex("^\\s*(?:[-*+]|\\d+[.)])?\\s*(?:\\[ ]\\s+)?")
    private val skipped = Regex("^\\s*(?:[-*+]\\s+)?\\[[xX]]|^\\s*#{1,6}\\s|^\\s*(?:---|```|!\\[\\[)")

    private val noted = Regex("\\s*\\(noted [^)]*\\)$")

    private fun unmarked(line: String) = line.replaceFirst(marker, "").trim()

    /** The words of a line, without a bullet, an open checkbox or the day it was noted. */
    fun plain(line: String): String = unmarked(line).replace(noted, "")

    private fun normal(line: String) = unmarked(line).lowercase().trim(' ', '.', ',', '!', ';').replace(Regex("\\s+"), " ")

    /** Lines that can match. Headings, finished tasks and links to recordings can't. */
    fun lines(notes: List<Note>): List<Match> = notes.flatMap { note ->
        note.lines.mapIndexedNotNull { i, line ->
            val text = plain(line)
            if (text.length !in 2..400 || skipped.containsMatchIn(line) || NoteSearch.tokens(text).isEmpty()) null
            else Match(note, LineRef(i + 1, line), text)
        }
    }

    /** The same line, apart from capitals and punctuation. A short item such as "milk" counts only within the note [target]. */
    fun exact(line: String, saved: List<Match>, target: Long?): Match? {
        val wanted = normal(line)
        if (wanted.isEmpty()) return null
        val long = NoteSearch.tokens(wanted).size >= 3
        return saved.filter { (long || it.note.id == target) && normal(it.line.text) == wanted }.maxByOrNull { it.note.id == target }
    }

    /** The saved line closest to [line], if it is close enough to ask the user about. */
    fun find(line: String, saved: List<Match>, meaning: Meaning?): Match? {
        val text = plain(line)
        val words = NoteSearch.tokens(text).size
        if (words == 0 || skipped.containsMatchIn(line) || text.length > 400) return null
        val others = saved.filter { normal(it.line.text) != normal(line) || words >= 3 }
        val scores = meaning?.scores(text, others.map { it.text })
        return others.mapIndexedNotNull { i, match ->
            val score = scores?.get(i) ?: Double.NaN
            if (score < CLOSE_WITH_SHARED_WORDS) return@mapIndexedNotNull null
            val shared = minOf(NoteSearch.covered(text, match.text), NoteSearch.covered(match.text, text))
            val word = minOf(words, NoteSearch.tokens(match.text).size) == 1
            when {
                score.isNaN() -> shared.takeIf { it >= 0.6 && !word }
                score >= (if (word) CLOSE_WORD else CLOSE) || shared >= 0.5 -> 1 + score
                else -> null
            }?.let { match to it }
        }.maxByOrNull { it.second }?.first
    }

    /** Notes that may be about the same thing as [message], the closest first. */
    fun notes(message: String, saved: List<Match>, meaning: Meaning?): List<Note> {
        if (meaning == null || message.isBlank()) return emptyList()
        val scores = meaning.scores(message.take(300), saved.map { it.text })
        return saved.indices.filter { scores[it] >= RELATED }.sortedByDescending { scores[it] }.map { saved[it].note }.distinct().take(2)
    }
}
