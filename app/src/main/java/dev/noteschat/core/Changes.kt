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

    /** Same position and text, or else the one line with that text. Never a guess. */
    private fun locate(lines: List<String>, ref: LineRef): Int? {
        val i = ref.number - 1
        if (lines.getOrNull(i) == ref.text) return i
        return lines.indices.filter { lines[it] == ref.text }.singleOrNull()
    }
}
