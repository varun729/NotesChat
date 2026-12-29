package dev.noteschat.core

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** [created] is known for notes that the app made since version 0.27. It is not part of the [body], so nobody edits it by accident. */
data class Note(val id: Long, val title: String, val body: String, val updatedAt: Long, val folder: String = "", val created: LocalDateTime? = null) {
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
    /** For a note that comes from somewhere else, and was [created] there. */
    fun create(title: String, body: String, created: LocalDateTime?): Note = create(title, body)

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

/** When a note was made: the property "created" at the top of its file, which Obsidian shows as date and time. */
object Created {
    private val alone = Regex("^---\ncreated: *([^\n]*)\n---(?:\n|$)")
    private val among = Regex("^---\n(?:(?!---\n)[^\n]*\n)*?created: *([^\n]*)\n")
    private val words = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm", Locale.ENGLISH)

    fun now(): LocalDateTime = LocalDateTime.now().withNano(0)

    fun head(at: LocalDateTime) = "---\ncreated: ${at.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))}\n---\n"

    /** The top of a file if "created" is all there is. With other properties, it stays with them in the text of the note. */
    fun headOf(text: String): String = alone.find(text)?.value.orEmpty()

    fun of(text: String): LocalDateTime? = among.find(text)?.let { m ->
        runCatching { LocalDateTime.parse(m.groupValues[1].trim(' ', '"', '\'').replace(' ', 'T')) }.getOrNull()
    }

    fun describe(at: LocalDateTime) = at.format(words) + if (at.hour < 12) " am" else " pm"
}
