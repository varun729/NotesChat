package dev.noteschat.core

data class LineRef(val number: Int, val text: String)

/** A change to existing text. Creating one has no effect on the notes. */
sealed interface Change {
    val noteId: Long
    val noteTitle: String

    data class ReplaceLine(
        override val noteId: Long,
        override val noteTitle: String,
        val old: LineRef,
        val new: String,
    ) : Change

    data class DeleteLines(
        override val noteId: Long,
        override val noteTitle: String,
        val lines: List<LineRef>,
    ) : Change

    data class RenameNote(
        override val noteId: Long,
        override val noteTitle: String,
        val newTitle: String,
    ) : Change

    data class DeleteNote(
        override val noteId: Long,
        override val noteTitle: String,
        val body: String,
    ) : Change

    /** Only the calendar changes, because no line in a note belongs to entry [event]. */
    data class EventOnly(val event: Long, override val noteTitle: String) : Change {
        override val noteId get() = NO_NOTE
    }

    /** A new wording of all the user's instructions. */
    data class RewriteInstructions(val old: String, val new: String) : Change {
        override val noteId get() = WithInstructions.ID
        override val noteTitle get() = WithInstructions.TITLE
    }

    companion object {
        const val NO_NOTE = -1L
    }
}

/** What happens to a calendar entry together with a [Change] to a note. Without [after], the entry is removed. */
data class EntryChange(val before: Entry, val after: Entry?)

enum class ProposalStatus { PENDING, APPLIED, DECLINED, OUTDATED }

/** One note taking in others. [mark] tells whether any of them has changed since the plan was made. */
data class PlannedGroup(
    val keep: Long,
    val title: String,
    val merge: List<Long>,
    val mergeTitles: List<String>,
    val mark: Int,
    val chosen: Boolean = true,
)

/** Something shown under an assistant message. */
sealed interface Card {
    val id: String

    companion object {
        /** For how long an addition or a joining of notes can be undone. */
        const val UNDO_MILLIS = 3 * 60 * 60 * 1000L
    }

    /** Text that was already added. [undone] is set if the user took it back. */
    data class Added(
        override val id: String,
        val noteId: Long,
        val noteTitle: String,
        val text: String,
        val createdNote: Boolean,
        val undone: Boolean = false,
        /** The calendar entry that was made with it. */
        val entry: Entry? = null,
    ) : Card

    /**
     * A calendar entry that could not be made, because the calendar was not open. The note has [line] already, made
     * from [words]. [entry] is complete except for its number, so the model is not needed to add it later.
     */
    data class Unscheduled(
        override val id: String,
        val entry: Entry,
        val noteId: Long,
        val noteTitle: String,
        val line: String,
        val words: String,
        val status: ProposalStatus = ProposalStatus.PENDING,
    ) : Card

    /** A change that waits for the user. */
    data class Proposal(
        override val id: String,
        val change: Change,
        val status: ProposalStatus = ProposalStatus.PENDING,
        /** Done together with [change], or neither is. */
        val calendar: List<EntryChange> = emptyList(),
        /** Why the app suggests this by itself. */
        val reason: String = "",
    ) : Card

    /**
     * A suggestion to join notes. Nothing happens until the user confirms it, for the chosen [groups] only.
     * [move] is the number of notes that were kept in the app and go to the vault first. In [groups], such notes
     * have the negative of their number.
     */
    data class Plan(
        override val id: String,
        val groups: List<PlannedGroup>,
        val status: ProposalStatus = ProposalStatus.PENDING,
        val outcome: String = "",
        val before: List<Consolidation.Before> = emptyList(),
        val move: Int = 0,
        /** When the notes were joined, in milliseconds. 0 in cards from before version 0.28. */
        val doneAt: Long = 0,
    ) : Card

    /** Text that was not added, because note [noteId] has it already. The user can add it again. */
    data class Duplicate(
        override val id: String,
        val noteId: Long,
        val noteTitle: String,
        val text: String,
        val status: ProposalStatus = ProposalStatus.PENDING,
    ) : Card

    /** New text [new] was saved in note [newNoteId], and [old] is much like it. The user can let it replace [old]. */
    data class Similar(
        override val id: String,
        val noteId: Long,
        val noteTitle: String,
        val old: LineRef,
        val newNoteId: Long,
        val new: String,
        val status: ProposalStatus = ProposalStatus.PENDING,
    ) : Card

    /** An alarm for the phone's clock, for [at] or, with [days], every week. Android can't take one back, so the user confirms it first. */
    data class Alarm(
        override val id: String,
        val at: java.time.LocalDateTime,
        val days: List<java.time.DayOfWeek>,
        val label: String,
        val status: ProposalStatus = ProposalStatus.PENDING,
    ) : Card

    /** Recordings that no note uses any more. Their files stay until the user answers this card. */
    data class Recording(
        override val id: String,
        val names: List<String>,
        val status: ProposalStatus = ProposalStatus.PENDING,
    ) : Card
}

/** The only code that edits or deletes. Call it only in response to the user confirming. */
class ChangeApplier(private val notes: EditableNotes, private val agenda: EditableAgenda? = null, private val links: EventLinks? = null) {

    /**
     * Changes the note and the calendar, or neither. Returns false if either is not as the user was shown.
     * The note goes first, because it can be put back exactly. A removed calendar entry can't: it would get a new number.
     */
    fun apply(card: Card.Proposal): Boolean {
        if (card.calendar.isEmpty()) return apply(card.change).also { if (it) follow(card.change) }
        val calendar = agenda ?: return false
        if (card.calendar.any { calendar.get(it.before.id)?.let { now -> now.removable && now.sameAs(it.before) } != true }) return false
        val putBack = reversibly(card.change) ?: return false
        val done = mutableListOf<EntryChange>()
        val all = card.calendar.all { c ->
            attempt { if (c.after == null) calendar.remove(c.before) else calendar.change(c.before, c.after) }.also { if (it) done += c }
        }
        if (!all) {
            putBack()
            done.forEach { c ->
                attempt {
                    if (c.after != null) calendar.change(c.after, c.before)
                    else calendar.add(c.before)?.let { relink(c.before.id, it.id) } != null
                }
            }
            return false
        }
        val line = (card.change as? Change.ReplaceLine)?.new
        for (c in card.calendar) {
            val link = links?.all()?.find { it.event == c.before.id } ?: continue
            links.remove(link.event)
            if (c.after != null) links.put(link.copy(line = line ?: link.line, title = c.after.title, start = c.after.start, allDay = c.after.allDay))
        }
        return true
    }

    /** The calendar belongs to another app, which can fail in its own ways. */
    private fun attempt(step: () -> Boolean): Boolean = try {
        step()
    } catch (_: RuntimeException) {
        false
    }

    /** Makes a change to a note. Returns how to take it back exactly, or null if it could not be made. */
    private fun reversibly(change: Change): (() -> Boolean)? {
        if (change is Change.EventOnly) return { true }
        val before = notes.get(change.noteId) ?: return null
        if (change is Change.DeleteNote) return if (before.title == change.noteTitle && before.body == change.body) delete(before) else null
        return if (apply(change)) restore(before) else null
    }

    private fun delete(note: Note): (() -> Boolean)? = notes.toTrash(note)?.let { name -> { notes.takeBack(note.id, name, replace = false) } }

    private fun restore(before: Note): () -> Boolean =
        { notes.get(before.id)?.let { notes.replaceIfUnchanged(it, before.title, before.body) } ?: false }

    private fun relink(old: Long, new: Long) {
        val link = links?.all()?.find { it.event == old } ?: return
        links.remove(old)
        links.put(link.copy(event = new))
    }

    /** Keeps the link between a line and its entry when only the line was changed. */
    private fun follow(change: Change) {
        if (change !is Change.ReplaceLine) return
        val link = links?.all()?.find { it.line == change.old.text } ?: return
        links.remove(link.event)
        if (EventLine.hasEntry(change.new)) links.put(link.copy(line = change.new, start = agenda?.get(link.event)?.start ?: link.start))
    }

    /** Returns false if the note no longer contains what the user was shown. */
    fun apply(change: Change): Boolean {
        if (change is Change.EventOnly) return true
        val note = notes.get(change.noteId) ?: return false
        return when (change) {
            is Change.ReplaceLine -> {
                val lines = note.lines.toMutableList()
                val at = locate(lines, change.old) ?: return false
                lines[at] = change.new
                notes.replaceIfUnchanged(note, note.title, lines.joinToString("\n"))
            }
            is Change.DeleteLines -> {
                val lines = note.lines
                val at = change.lines.map { locate(lines, it) ?: return false }.toSet()
                if (at.size != change.lines.size) return false
                val kept = lines.filterIndexed { i, _ -> i !in at }
                notes.replaceIfUnchanged(note, note.title, kept.joinToString("\n"))
            }
            is Change.EventOnly -> true
            is Change.RewriteInstructions ->
                note.body == change.old && notes.replaceIfUnchanged(note, note.title, change.new)
            is Change.RenameNote ->
                note.title == change.noteTitle &&
                    notes.replaceIfUnchanged(note, change.newTitle, note.body)
            is Change.DeleteNote ->
                note.title == change.noteTitle && note.body == change.body &&
                    notes.deleteIfUnchanged(note)
        }
    }

    /** Takes back an addition, only while the added text can still be identified exactly. */
    fun undo(card: Card.Added): Boolean {
        val entry = card.entry ?: return undoText(card)
        val calendar = agenda ?: return false
        // If the user has deleted the entry already, only the line is left to take back.
        val there = calendar.get(entry.id)
        if (there != null && !(there.removable && there.sameAs(entry))) return false
        val before = notes.get(card.noteId) ?: return false
        val putBack = (if (card.createdNote && before.body == card.text) delete(before) else if (undoText(card)) restore(before) else null) ?: return false
        if (there != null && !attempt { calendar.remove(entry) }) {
            putBack()
            return false
        }
        links?.remove(entry.id)
        return true
    }

    /** [line] is the new line of the note, or null if the note no longer has the old one. */
    class Scheduled(val entry: Entry, val line: String?)

    /** Makes an entry that had to wait for the calendar. Null if the calendar does not take it. */
    fun schedule(card: Card.Unscheduled, now: java.time.LocalDateTime): Scheduled? {
        val calendar = agenda?.takeIf { it.open } ?: return null
        val wanted = card.entry.run {
            // A series can still begin at its next day.
            if (rule == null) copy(alertMinutes = Entry.alertFor(start, allDay, reminder, now))
            else (rule.first(start.toLocalDate(), start.toLocalTime(), now) ?: return null).let { copy(start = it, end = it + java.time.Duration.between(start, end)) }
        }
        // The user may have added it in the calendar app in the meantime.
        val there = calendar.between(wanted.start, wanted.start.plusMinutes(1))
            .find { it.own && it.repeats == wanted.repeats && it.start == wanted.start && NoteSearch.tokens(it.title) == NoteSearch.tokens(wanted.title) }
            ?.let { if (it.repeats) calendar.get(it.id)?.takeIf { s -> s.sameAs(wanted) } else it }
        val entry = there ?: calendar.add(wanted) ?: return null
        val note = (listOfNotNull(notes.get(card.noteId)) + notes.all()).firstOrNull { n -> n.lines.count { it == card.line } == 1 } ?: return Scheduled(entry, null)
        val line = EventLine.of(card.words, entry)
        val changed = attempt { notes.replaceIfUnchanged(note, note.title, note.lines.joinToString("\n") { if (it == card.line) line else it }) }
        if (changed) links?.put(EventLink(entry.id, note.id, line, entry.title, entry.start, entry.allDay))
        return Scheduled(entry, line.takeIf { changed && note.id == card.noteId })
    }

    private fun undoText(card: Card.Added): Boolean {
        val note = notes.get(card.noteId) ?: return false
        if (card.createdNote && note.body == card.text) return notes.deleteIfUnchanged(note)
        val lines = note.lines
        val added = card.text.split("\n")
        val starts = (0..lines.size - added.size).filter { lines.subList(it, it + added.size) == added }
        val at = starts.singleOrNull() ?: return false
        val kept = lines.subList(0, at) + lines.subList(at + added.size, lines.size)
        return notes.replaceIfUnchanged(note, note.title, kept.joinToString("\n"))
    }

    /**
     * Lets the new text of [card] replace the old line. It ends up in the note that had the old line, and a
     * note that was only made for the new text goes away. Returns false if either text has changed since.
     */
    fun replaceOld(card: Card.Similar): Boolean {
        val target = notes.get(card.noteId) ?: return false
        val source = notes.get(card.newNoteId) ?: return false
        val at = locate(target.lines, card.old) ?: return false
        val new = card.new.split("\n")
        val from = (0..source.lines.size - new.size).filter { source.lines.subList(it, it + new.size) == new }.lastOrNull() ?: return false
        if (target.id == source.id) {
            return notes.replaceIfUnchanged(target, target.title, target.lines.filterIndexed { i, _ -> i != at }.joinToString("\n"))
        }
        val lines = target.lines.toMutableList().apply { set(at, card.new) }
        if (!notes.replaceIfUnchanged(target, target.title, lines.joinToString("\n"))) return false
        val rest = (source.lines.subList(0, from) + source.lines.subList(from + new.size, source.lines.size)).joinToString("\n")
        if (rest.isBlank()) notes.deleteIfUnchanged(source) else notes.replaceIfUnchanged(source, source.title, rest)
        return true
    }

    /** Same position and text, or else the one line with that text. Never a guess. */
    private fun locate(lines: List<String>, ref: LineRef): Int? {
        val i = ref.number - 1
        if (lines.getOrNull(i) == ref.text) return i
        return lines.indices.filter { lines[it] == ref.text }.singleOrNull()
    }
}
