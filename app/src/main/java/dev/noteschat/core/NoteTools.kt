package dev.noteschat.core

import java.time.LocalDate

/** The tools the model can call, in the OpenAPI form that LiteRT-LM expects. */
object ToolSpecs {
    private const val ID = """"note_id":{"type":"integer","description":"The number in [note N]"}"""
    private const val N = """"note_id":{"type":"integer"}"""

    val all: List<String> = listOf(
        spec("search_notes", "Find notes by keywords. An empty query lists every note title.",
            """"query":{"type":"string"}""", "query"),
        spec("read_note", "Read a note with its line numbers.",
            """$ID,"start_line":{"type":"integer","description":"First line to read, default 1"}""", "note_id"),
        spec("create_note", "Save new information as a new note. Happens immediately.",
            """"title":{"type":"string","description":"Short topic, 1 to 5 words"},"text":{"type":"string","description":"What to save. A list has one item per line, like milk\\neggs\\nbread"}""",
            "title", "text"),
        spec("append_to_note", "Add new lines at the end of an existing note. Happens immediately.",
            """$ID,"text":{"type":"string","description":"Only the new text. Several items go on separate lines, like tea\\nsugar"}""", "note_id", "text"),
        spec("replace_line", "Ask the user to approve changing one existing line, or taking part of it away.",
            """$ID,"line":{"type":"integer"},"new_text":{"type":"string","description":"The whole new line"}""",
            "note_id", "line", "new_text"),
        spec("delete_lines", "Ask the user to approve deleting whole lines from a note. Everything on each line is lost.",
            """$ID,"lines":{"type":"array","items":{"type":"integer"}}""", "note_id", "lines"),
        spec("rename_note", "Ask the user to approve a new title.",
            """$ID,"new_title":{"type":"string"}""", "note_id", "new_title"),
        spec("add_instruction", "Remember a lasting rule for how to handle all future messages. Not for notes or tasks.",
            """"rule":{"type":"string","description":"The rule as one clear sentence"}""", "rule"),
        spec("rewrite_instructions", "Ask the user to approve a new wording of all their instructions together. Only when they ask to reorganise, combine or shorten them.",
            """"text":{"type":"string","description":"Every rule, none left out, as one clear paragraph unless the user wants another form"}""", "text"),
        spec("delete_note", "Ask the user to approve deleting a whole note.", ID, "note_id"),
    )

    /** The same tools with only the descriptions that a name does not make clear. */
    val short: List<String> = listOf(
        spec("search_notes", "Find notes by keywords. Empty lists all titles.", """"query":{"type":"string"}""", "query"),
        spec("read_note", "Read a note.", """$N,"start_line":{"type":"integer"}""", "note_id"),
        spec("create_note", "Save new information as a new note.", """"title":{"type":"string","description":"1 to 5 words"},"text":{"type":"string"}""", "title", "text"),
        spec("append_to_note", "Add only the new lines to a note.", """$N,"text":{"type":"string"}""", "note_id", "text"),
        spec("replace_line", "Ask to change one line, or take part of it away.", """$N,"line":{"type":"integer"},"new_text":{"type":"string","description":"The whole new line"}""", "note_id", "line", "new_text"),
        spec("delete_lines", "Ask to delete whole lines.", """$N,"lines":{"type":"array","items":{"type":"integer"}}""", "note_id", "lines"),
        spec("rename_note", "Ask to change a title.", """$N,"new_title":{"type":"string"}""", "note_id", "new_title"),
        spec("add_instruction", "Add one lasting rule for you.", """"rule":{"type":"string"}""", "rule"),
        spec("rewrite_instructions", "Ask to reword all rules together.", """"text":{"type":"string"}""", "text"),
        spec("delete_note", "Ask to delete a whole note.", N, "note_id"),
    )

    private fun spec(name: String, description: String, properties: String, vararg required: String) =
        """{"name":"$name","description":"$description","parameters":{"type":"object","properties":{$properties},""" +
            """"required":[${required.joinToString(",") { "\"$it\"" }}]}}"""
}

/**
 * Runs the model's tool calls. Additions are written at once; anything that would alter existing
 * text only produces a [Card.Proposal]. One instance serves one user message.
 */
class NoteTools(
    private val notes: AppendOnlyNotes,
    private val userMessage: String,
    private val today: LocalDate,
    private val pending: List<Change>,
    private val newId: () -> String,
    /** A link to the sound of this message. It is added below the first text that goes into a note. */
    private val recording: String? = null,
    private val kind: Kind = Kind.SEVERAL,
    private val meaning: Meaning? = null,
    private val room: Room = Room.FULL,
    private val onCard: (Card) -> Unit,
) {
    private val done = mutableSetOf<Pair<String, Map<String, Any?>>>()
    private val proposed = pending.toMutableSet()

    private var recordingUsed = recording == null
    private var askedForAll = false
    private val addedNow = mutableSetOf<String>()
    private val onlyAddsRule = kind != Kind.SEVERAL && WithInstructions.onlyAdds(userMessage)

    /** A tool that should have saved or proposed something could not. */
    var failedToWrite = false
        private set

    /** A tool that saves or proposes something ran without an error, also if there was nothing new in it. */
    var wrote = false
        private set

    fun run(name: String, args: Map<String, Any?>): Map<String, Any?> = try {
        val toInstructions = name == "append_to_note" && args.int("note_id")?.toLong() == WithInstructions.ID
        if (name in kind.blocked || kind == Kind.RULE && name == "append_to_note" && !toInstructions) {
            fail("Not allowed, because this message is ${kind.guidance}")
        }
        val alters = name == "rewrite_instructions" ||
            name in setOf("replace_line", "delete_lines", "delete_note") && args.int("note_id")?.toLong() == WithInstructions.ID
        if (alters && onlyAddsRule) fail("The user only wants to add a rule. Use add_instruction and leave the others as they are")
        when (name) {
            "search_notes" -> search(args.text("query", allowBlank = true))
            "read_note" -> read(note(args), args.int("start_line") ?: 1)
            "create_note" -> once(name, args) { create(args.text("title"), args.text("text")) }
            "append_to_note" -> once(name, args) {
                note(args).let { if (it.id == WithInstructions.ID) instruct(args.text("text")) else append(it, args.text("text")) }
            }
            "add_instruction" -> once(name, args) { instruct(args.text("rule")) }
            "rewrite_instructions" -> rewriteInstructions(args.text("text"))
            "replace_line" -> replaceLine(note(args), args)
            "delete_lines" -> deleteLines(note(args), args.ints("lines"))
            "rename_note" -> renameNote(note(args), args.text("new_title").oneLine())
            "delete_note" -> note(args).let {
                if (it.id == WithInstructions.ID) deleteLines(it, it.lines.indices.map { i -> i + 1 })
                else propose(Change.DeleteNote(it.id, it.title, it.body))
            }
            else -> fail("There is no tool called $name")
        }.also { if (name != "search_notes" && name != "read_note") wrote = true }
    } catch (e: ToolInputException) {
        if (name != "search_notes" && name != "read_note") failedToWrite = true
        mapOf("error" to e.message)
    }

    private fun search(query: String): Map<String, Any?> {
        val all = notes.all()
        if (query.isBlank()) {
            return mapOf("total" to all.size, "titles" to all.take(if (room == Room.SMALL) 30 else 60).map { "[note ${it.id}] ${it.title}" })
        }
        val found = NoteSearch.search(all, query, 5)
        if (found.isEmpty()) return mapOf("result" to "No notes match.")
        return mapOf("result" to NoteFormat.block(found, minOf(2000, room.read)))
    }

    private fun read(note: Note, start: Int): Map<String, Any?> =
        mapOf("result" to NoteFormat.note(note, room.read, start.coerceAtLeast(1)))

    /** Creating a note that exists already means adding to it, not starting a second one. */
    private fun create(title: String, text: String): Map<String, Any?> {
        val wanted = NoteSearch.tokens(title)
        notes.all().firstOrNull { wanted.isNotEmpty() && NoteSearch.tokens(it.title) == wanted }?.let { return append(it, text) }
        val saved = Similar.lines(notes.all())
        val fresh = withoutDuplicates(expand(text), saved, null) ?: return nothingNew()
        val body = withRecording(fresh)
        val note = notes.create(title.oneLine().take(80), body)
        recordingUsed = true
        addedNow += fresh.lines()
        onCard(Card.Added(newId(), note.id, note.title, body, createdNote = true))
        askAboutSimilar(fresh, body, note.id, saved)
        return mapOf("status" to "saved", "note_id" to note.id)
    }

    private fun append(note: Note, text: String): Map<String, Any?> {
        val saved = Similar.lines(notes.all())
        val fresh = withoutDuplicates(expand(text), saved, note.id) ?: return nothingNew()
        val body = withRecording(fresh)
        notes.append(note.id, body) ?: fail("That note no longer exists")
        recordingUsed = true
        addedNow += fresh.lines()
        onCard(Card.Added(newId(), note.id, note.title, body, createdNote = false))
        askAboutSimilar(fresh, body, note.id, saved)
        return mapOf("status" to "saved", "note_id" to note.id)
    }

    private fun nothingNew() = mapOf("status" to "Nothing was added, because the notes already have exactly this. The app has told the user where.")

    /** Leaves out lines that are saved already, and shows the user which. Null if nothing is left. */
    private fun withoutDuplicates(text: String, saved: List<Similar.Match>, target: Long?): String? {
        val lines = text.split("\n")
        if (lines.size > 40) return text
        val found = lines.associateWith { Similar.exact(it, saved, target) }.filterValues { it != null }
        // The model repeated itself. Nothing to tell the user.
        if (lines.all { it.isBlank() || it in found && it in addedNow }) return null
        val rest = lines.filter { it !in found }
        // Taking single lines out of running text would damage it, so that is done only for lists.
        if (found.isEmpty() || rest.any { it.isNotBlank() } && lines.any { it.length > 80 }) return text
        found.entries.filter { it.key !in addedNow }.groupBy({ it.value!!.note }, { it.key }).forEach { (note, same) ->
            onCard(Card.Duplicate(newId(), note.id, note.title, same.joinToString("\n")))
        }
        return rest.takeIf { it.any(String::isNotBlank) }?.joinToString("\n")?.trim('\n')
    }

    /** The new text is saved in any case. This only offers to let it replace an older line like it. */
    private fun askAboutSimilar(fresh: String, body: String, noteId: Long, saved: List<Similar.Match>) {
        val lines = fresh.split("\n")
        if (lines.size > 10) return
        val claimed = proposed.flatMap { c ->
            when (c) {
                is Change.ReplaceLine -> listOf(c.noteId to c.old.text)
                is Change.DeleteLines -> c.lines.map { c.noteId to it.text }
                else -> emptyList()
            }
        }.toMutableSet()
        lines.mapNotNull { line -> Similar.find(line, saved, meaning)?.let { line to it } }.take(3).forEach { (line, match) ->
            if (!claimed.add(match.note.id to match.line.text)) return@forEach
            // A recording belongs to the text above it and moves with it.
            val new = if (lines.size == 1) body else line
            onCard(Card.Similar(newId(), match.note.id, match.note.title, match.line, noteId, new))
        }
    }

    private fun withRecording(text: String) = if (recordingUsed) text else "$text\n$recording"

    private fun plain(sentence: String) = sentence.trim().trimEnd('.', '!').lowercase()

    private fun instruct(rule: String): Map<String, Any?> {
        val current = notes.get(WithInstructions.ID) ?: fail("Instructions are not available")
        // The model sometimes repeats the rules that exist and puts the new one after them.
        val existing = current.lines.flatMap(NoteSearch::sentences).map(::plain).toSet()
        val line = NoteSearch.sentences(rule.oneLine()).filter { plain(it) !in existing }.joinToString(" ")
        if (line.isEmpty()) {
            return (if (onlyAddsRule) null else endRule(current, userMessage)) ?: mapOf("status" to "This instruction is already there")
        }
        // "Stop doing that" ends the rule that says so. A second, opposite rule would only confuse the model.
        if (!onlyAddsRule) endRule(current, line)?.let { return it }
        if (current.body.length + line.length + 1 > WithInstructions.MAX_CHARS) {
            fail("There is no room for more instructions. Tell the user to shorten them first")
        }
        notes.append(current.id, line)
        onCard(Card.Added(newId(), current.id, current.title, line, createdNote = false))
        return mapOf("status" to "The instruction is saved and applies from the next message")
    }

    /**
     * If [request] is "stop doing that", proposes removing the one rule that says so. In a paragraph the
     * other sentences stay. The model is not trusted with this, because it may leave the rule in.
     */
    private fun endRule(current: Note, request: String): Map<String, Any?>? {
        if (!ending.containsMatchIn(request)) return null
        val (at, rule) = current.lines
            .flatMapIndexed { i, line -> NoteSearch.sentences(line).map { i to it } }
            .filter { (_, rule) -> !ending.containsMatchIn(rule) }
            .maxByOrNull { (_, rule) -> NoteSearch.covered(request, rule) }
            ?.takeIf { (_, rule) -> NoteSearch.covered(request, rule) >= 0.75 } ?: return null
        val rest = NoteSearch.sentences(current.lines[at]) - rule
        return if (rest.isEmpty()) deleteLines(current, listOf(at + 1))
        else propose(Change.ReplaceLine(current.id, current.title, LineRef(at + 1, current.lines[at]), rest.joinToString(" ")))
    }

    private fun rewriteInstructions(text: String): Map<String, Any?> {
        val current = notes.get(WithInstructions.ID) ?: fail("Instructions are not available")
        val new = WithInstructions.clean(text)
        if (current.body.isEmpty()) fail("There are no instructions yet")
        if (new.isEmpty() || new == current.body) fail("The new text is the same as the current one")
        if (new.length > WithInstructions.MAX_CHARS) fail("The text is too long. Write it in under ${WithInstructions.MAX_CHARS} characters")
        // The model gets one more try. After that the user decides, with the same list on the card.
        val lost = NoteSearch.maybeLost(current.body, new)
        if (lost.isNotEmpty() && !askedForAll) {
            askedForAll = true
            fail("These rules are missing. Call rewrite_instructions again with every rule, also these: ${lost.joinToString(" ")}")
        }
        failedToWrite = false
        return propose(Change.RewriteInstructions(current.body, new))
    }

    private fun replaceLine(note: Note, args: Map<String, Any?>): Map<String, Any?> {
        if (note.id == WithInstructions.ID) endRule(note, userMessage)?.let { return it }
        val old = line(note, args.int("line") ?: fail("line is missing"))
        val text = args.text("new_text").oneLine()
        val new = if (note.id == WithInstructions.ID) text else Dates.pin(text, today)
        if (new == old.text) fail("The new text is the same as the current line")
        return propose(Change.ReplaceLine(note.id, note.title, old, new))
    }

    private fun deleteLines(note: Note, numbers: List<Int>): Map<String, Any?> {
        if (numbers.isEmpty()) fail("lines is empty")
        return propose(Change.DeleteLines(note.id, note.title, numbers.distinct().sorted().map { line(note, it) }))
    }

    private fun renameNote(note: Note, title: String): Map<String, Any?> {
        if (note.id == WithInstructions.ID) fail("The instructions can't be renamed")
        if (title == note.title) fail("The note already has that title")
        return propose(Change.RenameNote(note.id, note.title, title.take(80)))
    }

    private fun propose(change: Change): Map<String, Any?> {
        if (proposed.add(change)) onCard(Card.Proposal(newId(), change))
        return mapOf(
            "status" to "NOT done yet. The app is now showing the user this change with Confirm and Cancel buttons.",
        )
    }

    /** Small models sometimes repeat a call; the same text must not be added twice for one message. */
    private fun once(name: String, args: Map<String, Any?>, block: () -> Map<String, Any?>): Map<String, Any?> {
        if ((name to args) in done) return mapOf("status" to "already saved")
        return block().also { done += name to args }
    }

    /** A message saved word for word stays that way. Other text gets dates for words like "tomorrow". */
    private fun expand(text: String): String =
        (if (MESSAGE_TOKEN in text) text.replace(MESSAGE_TOKEN, userMessage) else Dates.pin(text, today))
            .replace("\r\n", "\n").trim('\n', ' ')
            .ifEmpty { fail("text is empty") }

    private fun note(args: Map<String, Any?>): Note {
        val id = args.int("note_id") ?: fail("note_id is missing")
        return notes.get(id.toLong()) ?: fail("There is no note $id. Use search_notes to find the right one")
    }

    private fun line(note: Note, number: Int): LineRef =
        note.lines.getOrNull(number - 1)?.let { LineRef(number, it) }
            ?: fail("Note ${note.id} has lines 1 to ${note.lines.size}. Use read_note to check")

    companion object {
        /** The model writes this instead of retyping a long message, so long text is saved verbatim. */
        const val MESSAGE_TOKEN = "\$MESSAGE"
        private val ending = Regex("(?i)\\b(stop|do not|don'?t|no longer|not any ?more|never|band karo?|mat)\\b")
    }
}

private class ToolInputException(message: String) : Exception(message)

private fun fail(message: String): Nothing = throw ToolInputException(message)

private fun String.oneLine() = replace(Regex("\\s*\\n\\s*"), " ").trim()

private fun Map<String, Any?>.text(key: String, allowBlank: Boolean = false): String {
    val value = this[key]?.toString() ?: ""
    if (value.isBlank() && !allowBlank) fail("$key is missing")
    return value
}

private fun toInt(value: Any?): Int? = when (value) {
    is Number -> value.toDouble().let { d -> d.toInt().takeIf { it.toDouble() == d } }
    is String -> value.trim().toIntOrNull()
    else -> null
}

private fun Map<String, Any?>.int(key: String): Int? = toInt(this[key])

private fun Map<String, Any?>.ints(key: String): List<Int> = when (val value = this[key]) {
    is List<*> -> value.map { toInt(it) ?: fail("$key must be whole numbers") }
    else -> listOfNotNull(toInt(value))
}

/** How notes are shown to the model. */
object NoteFormat {
    fun note(note: Note, maxChars: Int, start: Int = 1): String = buildString {
        append("[note ${note.id}] ${note.title}")
        val lines = note.lines
        for (i in (start - 1) until lines.size) {
            val row = "\n${i + 1}| ${Recordings.describe(lines[i])}"
            if (length + row.length > maxChars) {
                if (i == start - 1) append(row.take((maxChars - length).coerceAtLeast(0)))
                append("\n(cut here; read_note with start_line ${if (i == start - 1) i + 2 else i + 1} shows more)")
                break
            }
            append(row)
        }
    }

    fun block(notes: List<Note>, maxChars: Int): String {
        val each = maxChars / notes.size.coerceAtLeast(1)
        return notes.joinToString("\n\n") { note(it, each) }
    }
}
