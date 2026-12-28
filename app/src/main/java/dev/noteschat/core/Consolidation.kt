package dev.noteschat.core

/**
 * Finds notes that belong together and joins them. It only makes a plan. The texts are joined word for word,
 * never rewritten by a model, so nothing can get lost or be made up. Notes that other parts of a vault depend
 * on are not merged away: notes that are linked to, that have properties, daily notes, templates and drawings.
 */
object Consolidation {
    data class Group(val keep: Note, val merge: List<Note>)

    /** What joining a group gives, and how many exact repeats were left out. */
    data class Joined(val body: String, val repeats: Int)

    private const val NEAR = 0.82
    private const val MOST = 6
    private const val MAX_CHARS = 20_000
    private val date = Regex("^\\d{4}[-. ]?\\d{2}([-. ]?\\d{2})?\\b|^\\d{4}-W\\d{2}")
    private val wikiLink = Regex("\\[\\[([^\\]|#^]+)")
    private val markdownLink = Regex("\\]\\(<?([^)>#]+?)\\.md[)>#]")

    /** The titles that [text] links to, in lower case. */
    fun links(text: String): List<String> =
        (wikiLink.findAll(text).map { it.groupValues[1] } + markdownLink.findAll(text).map { it.groupValues[1].let { try { java.net.URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") } catch (_: IllegalArgumentException) { it } } })
            .map { it.substringAfterLast('/').removeSuffix(".md").trim().lowercase() }.toList()

    /** Notes that may be part of a merge at all. */
    fun eligible(notes: List<Note>): List<Note> = notes.filter {
        it.body.isNotBlank() && it.body.length <= MAX_CHARS && !date.containsMatchIn(it.title) &&
            !it.folder.contains("template", ignoreCase = true) && "excalidraw" !in it.title.lowercase() &&
            "excalidraw-plugin" !in it.body && !it.title.equals("Voice notes", ignoreCase = true)
    }

    /** Whether something depends on this file staying where it is. It can still take in other notes. */
    fun mustStay(note: Note, linked: Set<String>, instructions: String): Boolean =
        note.title.lowercase() in linked || note.body.startsWith("---\n") ||
            instructions.contains(note.title, ignoreCase = true) && note.title.length >= 3

    /** Notes to ask the model about, the most typical one first. [near] is how close the closest two of them are, and [sure] whether that is enough to expect a match. */
    data class Candidate(val notes: List<Note>, val near: Double, val sure: Boolean)

    /**
     * Sets of notes close in meaning, within one folder, and after them the closest pairs of the rest, because the
     * small model does not see everything that belongs together. The model then decides about each.
     */
    fun candidates(notes: List<Note>, meaning: Meaning, goOn: () -> Boolean = { true }): List<Candidate> {
        val sure = mutableListOf<Candidate>()
        val rest = mutableListOf<Candidate>()
        for (inFolder in notes.groupBy { it.folder }.values.filter { it.size > 1 }) {
            val near = meaning.compare(inFolder.map(::gist), goOn)
            if (!goOn()) return emptyList()
            val pairs = inFolder.indices.flatMap { a -> (a + 1 until inFolder.size).map { b -> a to b } }
                .sortedByDescending { (a, b) -> near[a][b] }
            val sets = mutableListOf<MutableSet<Int>>()
            for ((a, b) in pairs.filter { (a, b) -> near[a][b] >= NEAR || sameTitle(inFolder[a], inFolder[b]) }) {
                val sa = sets.find { a in it }
                val sb = sets.find { b in it }
                fun fits(set: Set<Int>, one: Int) = set.size < MOST && set.map { near[it][one] }.average() >= NEAR
                when {
                    sa == null && sb == null -> sets += mutableSetOf(a, b)
                    sa != null && sb == null -> if (fits(sa, b)) sa += b
                    sb != null && sa == null -> if (fits(sb, a)) sb += a
                }
            }
            sets.mapTo(sure) { set -> Candidate(set.sortedByDescending { a -> set.sumOf { near[a][it] } }.map(inFolder::get), set.maxOf { a -> set.filter { it != a }.maxOf { near[a][it] } }, sure = true) }
            // Also close ones, if each of the two went into another set.
            pairs.filter { (a, b) -> sets.none { a in it && b in it } }.take(MOST_MORE * MOST_SETS)
                .mapTo(rest) { (a, b) -> Candidate(listOf(inFolder[a], inFolder[b]), near[a][b], sure = false) }
        }
        // One note that is a little like everything must not use up all the places.
        val times = HashMap<Long, Int>()
        val more = rest.sortedByDescending { it.near }.filter { c ->
            c.notes.all { (times[it.id] ?: 0) < 2 }.also { if (it) c.notes.forEach { n -> times.merge(n.id, 1, Int::plus) } }
        }
        return sure.take(MOST_SETS) + more.take(minOf(MOST_MORE, MOST_SETS - minOf(sure.size, MOST_SETS)))
    }

    /**
     * Asks the model about each of [sets] and gives what belongs together. In sets of three or more it sometimes lets a
     * stranger in, so each note of those is compared once more with the most typical one alone.
     */
    suspend fun find(
        sets: List<List<Note>>,
        ask: suspend (List<String>, (Int, String) -> Unit) -> Unit,
        onAnswer: (index: Int, asked: List<Note>, together: List<Note>, answer: String) -> Unit,
    ): List<List<Note>> {
        val found = mutableListOf<List<Note>>()
        ask(sets.map(::question)) { i, answer -> parse(answer, sets[i]).let { onAnswer(i, sets[i], it, answer); found += it } }
        val (large, small) = found.partition { it.size > 2 }
        val pairs = large.flatMap { set -> set.drop(1).map { listOf(set.first(), it) } }
        val sure = mutableListOf<List<Note>>()
        if (pairs.isNotEmpty()) ask(pairs.map(::question)) { i, answer -> parse(answer, pairs[i]).let { onAnswer(sets.size + i, pairs[i], it, answer); sure += it } }
        return combine(small + sure)
    }

    /** What the model said belongs together, with each note in one set only. Sets that share a note become one. */
    fun combine(found: List<List<Note>>): List<List<Note>> {
        val sets = mutableListOf<List<Note>>()
        for (new in found.filter { it.size > 1 }) {
            val shared = sets.filter { set -> set.any { a -> new.any { it.id == a.id } } }
            val all = (shared.flatten() + new).distinctBy { it.id }
            if (all.size <= MOST) {
                sets.removeAll(shared)
                sets += all
            } else {
                val taken = shared.flatten().map { it.id }.toSet()
                new.filter { it.id !in taken }.takeIf { it.size > 1 }?.let(sets::add)
            }
        }
        return sets
    }

    private fun sameTitle(a: Note, b: Note) = a.titleWords.isNotEmpty() && a.titleWords == b.titleWords

    private fun gist(note: Note) = "${note.title}: ${start(note, 300)}"

    private fun start(note: Note, chars: Int): String {
        val body = if (note.body.startsWith("---\n")) note.body.substringAfter("\n---\n", "") else note.body
        return Recordings.describe(body, " ").lines().filter { it.isNotBlank() }.joinToString("; ") { Similar.plain(it) }.take(chars)
    }

    fun question(set: List<Note>): String = buildString {
        append("These notes from one person may belong together:\n\n")
        set.forEachIndexed { i, n -> append("${i + 1}. \"${n.title}\": ${start(n, 260)}\n") }
        append("\nFirst write one line for each note with its number and its exact subject, naming the person, place, dish, project or ")
        append("thing it is about. Then write a last line that starts with \"Together:\" and gives the numbers of the notes that have the ")
        append("same subject, such as \"Together: 1,3\". Two lists for the same purpose, such as shopping or exercise, count as the same ")
        append("subject even if they list different things, and so do two notes about the same trip. Notes about two different people, such as two children, ")
        append("about two dishes, two products or trips to two places do not. If there are none, write \"Together: none\".")
    }

    private val numbers = Regex("\\d+(?:\\s*(?:,|and|&)\\s*(?:and )?(?:note )?\\d+)*")

    fun parse(answer: String, set: List<Note>): List<Note> =
        Regex("\\d+").findAll(numbers.find(answer.lines().lastOrNull { it.contains("together", ignoreCase = true) }.orEmpty())?.value.orEmpty())
            .mapNotNull { n -> n.value.toIntOrNull()?.let { set.getOrNull(it - 1) } }.distinct().toList().sortedBy(set::indexOf).takeIf { it.size > 1 }.orEmpty()

    /**
     * The notes of a vault together with those still in the app, which get negative numbers. Each of the latter is
     * looked at with the folder of the vault note it is closest to.
     */
    fun together(vault: List<Note>, inApp: List<Note>, meaning: Meaning): List<Note> {
        val others = eligible(vault)
        val gists = others.map(::gist)
        return inApp.map { note ->
            val near = if (others.isEmpty()) DoubleArray(0) else meaning.scores(gist(note), gists)
            val home = others.firstOrNull { sameTitle(it, note) }
                ?: near.indices.maxByOrNull { near[it] }?.takeIf { near[it] >= NEAR }?.let(others::get)
            note.copy(id = -note.id, folder = home?.folder.orEmpty())
        } + vault
    }

    /** Chooses the note that stays: one that must, or else the longest, in the vault if any is there. Null if fewer than two can be joined. */
    fun group(chosen: List<Note>, stays: (Note) -> Boolean): Group? {
        val fixed = chosen.filter(stays)
        val keep = fixed.maxByOrNull { it.body.length } ?: chosen.maxWithOrNull(compareBy({ it.id > 0 }, { it.body.length })) ?: return null
        val merge = (chosen - fixed.toSet() - keep).sortedBy { it.updatedAt }
        return if (merge.isEmpty()) null else Group(keep, merge)
    }

    /** The kept note, followed by each other note under its title. Lines that would be exact repeats are left out. */
    fun join(group: Group): Joined {
        val seen = group.keep.lines.mapTo(HashSet(), ::same)
        var repeats = 0
        val body = StringBuilder(group.keep.body.trimEnd())
        for (note in group.merge) {
            // "Advance paid" in the note about Ravi says nothing about Sita. Only two notes with one title are the same list.
            // Under a heading or another line, inside code, tables and running text, a repeated line has its place.
            val plain = sameTitle(note, group.keep) && (note.lines + group.keep.lines).none { it.startsWith("#") || it.startsWith("\t") || it.startsWith("  ") } && note.lines.none { it.startsWith("```") || it.trimStart().startsWith("|") }
            val rest = note.lines.filter { line ->
                val repeat = plain && line.length <= 200 && NoteSearch.tokens(line).isNotEmpty() && !Recordings.isLink(line) && same(line) in seen
                if (repeat) repeats++
                !repeat
            }
            note.lines.mapTo(seen, ::same)
            if (rest.any { it.isNotBlank() }) body.append("\n\n## ${note.title}\n\n${rest.joinToString("\n").trim('\n')}")
        }
        return Joined(body.toString(), repeats)
    }

    private fun same(line: String) = line.trim()

    const val MOST_NOTES = 1500
    const val MOST_SETS = 20

    /** How many pairs the model is asked about although they are not very close. */
    const val MOST_MORE = 8

    private val asked = Regex(
        "(?i)\\b(consolidate|merge|combine|tidy( up)?|organi[sz]e|clean up|declutter)\\b[^.?\\n]{0,20}" +
            "\\b((all|saare|sab|my|mere|the)( of)?( my| the| mere)?( obsidian)? notes|(my |the |entire |whole |obsidian )*vault)\\b",
    )
    private val somethingElse = Regex("(?i)^\\s*(add|remind|note|save|write|from now|always|likho|yaad)\\b|\\brules?\\b")

    /** Whether the message asks to consolidate everything, rather than something about certain notes. */
    fun isAskedFor(message: String): Boolean = asked.containsMatchIn(message) && !somethingElse.containsMatchIn(message) &&
        // "Organise my notes for the meeting on Monday" is something to remember.
        (NoteSearch.tokens(asked.replace(message, " ")) - around).isEmpty()

    private val around = setOf("please", "can", "could", "you", "now", "again", "together", "for", "me", "up", "kar", "karo", "do", "dena", "the", "my", "all", "everything",
        "and", "them", "into", "one", "it", "this", "so", "that", "are", "is", "to", "want", "need", "i", "let", "s", "lets", "hey", "ok", "okay", "app", "obsidian", "vault", "notes", "in", "of", "similar", "duplicate", "duplicates", "remove")

    fun mark(notes: List<Note>): Int = notes.fold(7) { h, n -> 31 * (31 * h + n.title.hashCode()) + n.body.hashCode() }

    fun planned(group: Group) = PlannedGroup(
        group.keep.id, group.keep.title, group.merge.map { it.id }, group.merge.map { it.title }, mark(listOf(group.keep) + group.merge),
    )

    /** What the user reads before deciding. It says what was done: how many notes were compared, and how many sets [by] was asked about. */
    fun summary(looked: Int, checked: Int, groups: List<Group>, vault: Boolean, move: Int = 0, by: String = "Gemma", leftOut: Int = 0): String {
        fun notes(n: Int) = if (n == 1) "1 note" else "$n notes"
        val moving = when (move) {
            0 -> ""
            1 -> "1 note is still in the app and would move to the vault. "
            else -> "$move notes are still in the app and would move to the vault. "
        }
        val done = "I compared ${notes(looked)}" + when (checked) {
            0 -> ", but no two of them are in the same folder, so there was nothing to check. "
            1 -> ", and $by checked the closest set. "
            else -> ", and $by checked the $checked closest sets. "
        } + when (leftOut) {
            0 -> ""
            1 -> "1 other took no part, because it is a daily note, a template, a drawing, empty or very long. "
            else -> "$leftOut others took no part, because they are daily notes, templates, drawings, empty or very long. "
        }
        if (groups.isEmpty()) return done + (if (checked > 0) "None clearly belong together. " else "") +
            if (move == 0) "Nothing was changed." else moving + "Nothing has changed yet."
        val gone = groups.sumOf { it.merge.size }
        val repeats = groups.sumOf { join(it).repeats }
        return "$done$moving${notes(gone + groups.size)} could become ${groups.size}. " +
            "Each note below takes in the others, under a heading with their old title. " +
            "The text stays word for word" + (if (repeats > 0) ", except for $repeats exact ${if (repeats == 1) "repeat" else "repeats"}" else "") + ". " +
            (if (vault) "The files that are no longer needed move to the vault's .trash folder. " else "") +
            "Nothing has changed yet."
    }

    /**
     * What undoing a joined group takes: the names in the trash of the kept note as it was ([copy]) and of the
     * notes it took in ([merged], by note), and a [mark] of the joined note to see whether it was edited since.
     */
    data class Before(val keep: Long, val copy: String, val mark: Int, val merged: Map<Long, String>)

    /** The same group after its notes from the app moved to the vault. Null if one changed after the plan or did not move. */
    fun moved(planned: PlannedGroup, before: (Long) -> Note?, new: Map<Long, Long>, notes: EditableNotes): PlannedGroup? {
        val old = (listOf(planned.keep) + planned.merge).map { before(it) ?: return null }
        if (mark(old) != planned.mark) return null
        val now = old.map { note ->
            if (note.id < 0) notes.get(new[note.id] ?: return null) ?: return null
            else notes.get(note.id)?.takeIf { it.title == note.title && it.body == note.body } ?: return null
        }
        return planned.copy(keep = now.first().id, merge = now.drop(1).map { it.id }, mark = mark(now))
    }

    /** Joins one group. Null if any of its notes changed after the plan, and then no note is touched. */
    fun apply(planned: PlannedGroup, notes: EditableNotes): Before? {
        val keep = notes.get(planned.keep) ?: return null
        val merge = planned.merge.map { notes.get(it) ?: return null }
        if (mark(listOf(keep) + merge) != planned.mark) return null
        val joined = join(Group(keep, merge.zip(planned.mergeTitles) { note, title -> note.copy(title = title) })).body
        val copy = notes.copyToTrash(keep) ?: return null
        if (!notes.replaceIfUnchanged(keep, keep.title, joined)) return null
        // A note that changes at this very moment stays. Its text is then in both places, never in none.
        val gone = merge.mapNotNull { note -> notes.toTrash(note)?.let { note.id to it } }.toMap()
        return Before(keep.id, copy, mark(listOf(keep.copy(body = joined))), gone)
    }

    /** Puts a joined group back. Returns false, and changes nothing, if the joined note was edited or the trash emptied. */
    fun undo(before: Before, notes: EditableNotes): Boolean {
        val now = notes.get(before.keep) ?: return false
        if (mark(listOf(now)) != before.mark || !(before.merged.values + before.copy).all(notes::inTrash)) return false
        if (before.merged.keys.any { notes.get(it) != null }) return false
        return before.merged.all { (id, name) -> notes.takeBack(id, name, replace = false) } &&
            notes.takeBack(before.keep, before.copy, replace = true)
    }
}
