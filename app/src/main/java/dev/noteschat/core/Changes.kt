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

    /** A new wording of all the user's instructions. */
    data class RewriteInstructions(val old: String, val new: String) : Change {
        override val noteId get() = WithInstructions.ID
        override val noteTitle get() = WithInstructions.TITLE
    }
}

enum class ProposalStatus { PENDING, APPLIED, DECLINED, OUTDATED }

/** Something shown under an assistant message. */
/** One note taking in others. [mark] tells whether any of them has changed since the plan was made. */
data class PlannedGroup(
    val keep: Long,
    val title: String,
    val merge: List<Long>,
    val mergeTitles: List<String>,
    val mark: Int,
    val chosen: Boolean = true,
)

sealed interface Card {
    val id: String

    /** Text that was already added. [undone] is set if the user took it back. */
    data class Added(
        override val id: String,
        val noteId: Long,
        val noteTitle: String,
        val text: String,
        val createdNote: Boolean,
        val undone: Boolean = false,
    ) : Card

    /** A change that waits for the user. */
    data class Proposal(
        override val id: String,
        val change: Change,
        val status: ProposalStatus = ProposalStatus.PENDING,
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

    /** Recordings that no note uses any more. Their files stay until the user answers this card. */
    data class Recording(
        override val id: String,
        val names: List<String>,
        val status: ProposalStatus = ProposalStatus.PENDING,
    ) : Card
}

/** The only code that edits or deletes. Call it only in response to the user confirming. */
class ChangeApplier(private val notes: EditableNotes) {

    /** Returns false if the note no longer contains what the user was shown. */
    fun apply(change: Change): Boolean {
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
