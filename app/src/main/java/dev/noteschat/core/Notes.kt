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

    /** Like [deleteIfUnchanged], but returns the name the file has in the trash, or null if nothing happened. */
    fun toTrash(expected: Note): String?

    /** Puts a copy into the trash and leaves the note where it is. Null if the note is not as [expected]. */
    fun copyToTrash(expected: Note): String?

    fun inTrash(name: String): Boolean

    /** Moves a file from the trash to the place of note [id]. An existing file is only replaced if [replace] is set. */
    fun takeBack(id: Long, name: String, replace: Boolean): Boolean

    /** Titles, in lower case, that notes or other files link to. */
    fun linked(): Set<String> = all().flatMapTo(HashSet()) { Consolidation.links(it.body) }
}
