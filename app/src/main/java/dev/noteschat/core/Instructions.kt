package dev.noteschat.core

/** Keeps the user's standing instructions, one per line. */
interface InstructionStore {
    var text: String
}

/**
 * The notes together with the user's instructions, which appear as note [ID]. Changing or removing an
 * instruction is therefore an ordinary change to existing text, and waits for the user like any other.
 * Instructions are not listed or searched with the notes. They are part of the system prompt.
 */
class WithInstructions(private val notes: EditableNotes, private val store: InstructionStore) : EditableNotes {

    override fun all(): List<Note> = notes.all()

    override fun get(id: Long): Note? = if (id == ID) note() else notes.get(id)

    override fun create(title: String, body: String): Note = notes.create(title, body)

    override fun create(title: String, body: String, created: java.time.LocalDateTime?): Note = notes.create(title, body, created)

    override fun append(id: Long, text: String): Note? = if (id != ID) notes.append(id, text) else synchronized(store) {
        store.text = if (store.text.isEmpty()) text else store.text + "\n" + text
        note()
    }

    override fun replaceIfUnchanged(expected: Note, title: String, body: String): Boolean =
        if (expected.id != ID) notes.replaceIfUnchanged(expected, title, body) else synchronized(store) {
            (store.text == expected.body).also { if (it) store.text = body }
        }

    override fun deleteIfUnchanged(expected: Note): Boolean =
        if (expected.id != ID) notes.deleteIfUnchanged(expected) else replaceIfUnchanged(expected, TITLE, "")

    override fun toTrash(expected: Note): String? = if (expected.id == ID) null else notes.toTrash(expected)

    override fun copyToTrash(expected: Note): String? = if (expected.id == ID) null else notes.copyToTrash(expected)

    override fun inTrash(name: String): Boolean = notes.inTrash(name)

    override fun takeBack(id: Long, name: String, replace: Boolean): Boolean = id != ID && notes.takeBack(id, name, replace)

    override fun linked(): Set<String> = notes.linked()

    private fun note() = Note(ID, TITLE, store.text, 0)

    companion object {
        const val ID = 0L
        const val TITLE = "Instructions"

        /** Instructions are read before every message, so they must stay short. */
        const val MAX_CHARS = 1200

        /**
         * After a note was renamed: changes to offer for the instructions that still use its old title. Only the
         * last mention changes, since "put todo tasks in Todo tasks" names the kind of note first and the note last.
         */
        fun afterRename(instructions: String, rename: Change.RenameNote): List<Change> =
            instructions.lines().mapIndexedNotNull { i, line ->
                val at = line.lastIndexOf(rename.noteTitle).takeIf { it >= 0 } ?: line.lastIndexOf(rename.noteTitle, ignoreCase = true)
                if (at < 0 || rename.noteTitle.isEmpty()) return@mapIndexedNotNull null
                val updated = line.replaceRange(at, at + rename.noteTitle.length, rename.newTitle)
                Change.ReplaceLine(ID, TITLE, LineRef(i + 1, line), updated)
            }

        private val asksToAdd = Regex(
            "(?i)\\b(add|append|jodo|jod do)\\b[^.\\n]{0,60}\\b(rules?|instructions?)\\b|\\b(another|one more|ek aur|also a) (rule|instruction)\\b|\\bnew (rule|instruction) *:",
        )

        fun fits(current: String, rule: String) =
            current.length + (if (current.isEmpty()) 0 else 1) + clean(rule).length <= MAX_CHARS

        /** The user wants to add to the instructions, so what is there already must stay as it is. */
        fun onlyAdds(message: String): Boolean = asksToAdd.containsMatchIn(message)

        fun clean(text: String): String = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }
}
