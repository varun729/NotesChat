package dev.noteschat.core

data class Note(val id: Long, val title: String, val body: String, val updatedAt: Long, val folder: String = "") {
    val lines: List<String> get() = if (body.isEmpty()) emptyList() else body.split("\n")

    // Kept for searching. A vault can hold thousands of notes, and most are unchanged between messages.
    internal val titleWords by lazy { NoteSearch.tokens(title).toSet() }
    internal val bodyWords by lazy { NoteSearch.tokens(Recordings.describe(body, " ")).toSet() }
}

/**
 * Everything the language model is allowed to touch: reading, and adding new text.
 * There is deliberately no way to change or remove existing text through this type.
 */
interface AppendOnlyNotes {
    fun all(): List<Note>
    fun get(id: Long): Note?
    fun create(title: String, body: String): Note

    /** Adds [text] after the existing body. Returns null if the note does not exist. */
    fun append(id: Long, text: String): Note?
}

/** Full access. Only [ChangeApplier], which runs after a user's confirmation, receives this. */
interface EditableNotes : AppendOnlyNotes {
    /** Writes only if the stored note still equals [expected]; returns false otherwise. */
    fun replaceIfUnchanged(expected: Note, title: String, body: String): Boolean

    /** Deletes only if the stored note still equals [expected]; returns false otherwise. */
    fun deleteIfUnchanged(expected: Note): Boolean

    /** Puts back a note that was deleted. Returns false if something else has its place now. */
    fun restore(note: Note): Boolean

    /** Titles, in lower case, that notes or other files link to. */
    fun linked(): Set<String> = all().flatMapTo(HashSet()) { Consolidation.links(it.body) }
}
