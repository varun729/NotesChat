package dev.noteschat.core

import java.io.File
import java.io.IOException
import java.time.LocalDateTime

/** Remembers a small, stable number for each file, for the model and for saved confirmations. */
interface PathIds {
    fun idOf(path: String): Long
    fun pathOf(id: Long): String?
    fun moved(from: String, to: String)
}

/**
 * The Markdown files of an Obsidian vault as notes. The file name is the title. Files are read again
 * whenever they change, so edits made in Obsidian are seen, and each write replaces a file in one step.
 */
class VaultNotes(private val root: File, private val ids: PathIds, private val now: () -> LocalDateTime = Created::now) : EditableNotes {

    /** A file as text, with the details that a write must put back. [head] is the property with the time when it was created. */
    private class Read(val note: Note, val head: String, val size: Long, val crlf: Boolean, val endsWithNewline: Boolean, val utf8: Boolean)

    private val cache = HashMap<String, Read>()

    @Synchronized
    override fun all(): List<Note> {
        if (!root.isDirectory || root.list() == null) throw IOException("The Obsidian vault can't be opened")
        val seen = root.walkTopDown()
            .onEnter { it == root || !it.name.startsWith(".") }
            .filter { it.isFile && it.extension.equals("md", ignoreCase = true) && !it.name.startsWith(".") && it.length() <= MAX_BYTES }
            .mapNotNull { file -> path(file).let { p -> load(p)?.let { p to it.note } } }
            .toMap()
        cache.keys.retainAll(seen.keys)
        return seen.values.sortedByDescending { it.updatedAt }
    }

    @Synchronized
    override fun get(id: Long): Note? = ids.pathOf(id)?.let(::load)?.note

    override fun create(title: String, body: String): Note = create(title, body, now())

    @Synchronized
    override fun create(title: String, body: String, created: LocalDateTime?): Note {
        val file = free(root, fileName(title))
        // A text that starts with properties has them already.
        write(file, if (created == null || body.startsWith("---\n")) body else Created.head(created) + body)
        return checkNotNull(load(path(file))).note
    }

    @Synchronized
    override fun append(id: Long, text: String): Note? {
        val path = ids.pathOf(id) ?: return null
        val read = load(path, fresh = true) ?: return null
        val body = read.note.body
        if (!read.utf8) throw IOException("\"${read.note.title}\" is not in UTF-8, so the app does not write to it")
        write(File(root, path), encode(if (body.isEmpty()) text else "$body\n$text", read))
        return load(path, fresh = true)?.note
    }

    @Synchronized
    override fun replaceIfUnchanged(expected: Note, title: String, body: String): Boolean {
        val path = ids.pathOf(expected.id) ?: return false
        val read = load(path, fresh = true) ?: return false
        if (read.note.title != expected.title || read.note.body != expected.body) return false
        val file = File(root, path)
        if (body != expected.body) if (read.utf8) write(file, encode(body, read)) else return false
        if (title != expected.title) {
            // Android's storage does not tell "shopping" and "Shopping" apart, so the file itself would be in the way.
            val name = fileName(title)
            val target = if (name.equals(file.nameWithoutExtension, ignoreCase = true)) File(file.parentFile ?: root, "$name.md") else free(file.parentFile ?: root, name)
            if (!file.renameTo(target)) return false
            cache.remove(path)
            ids.moved(path, path(target))
        }
        return true
    }

    /** Moves the file to the vault's .trash folder, which is also what Obsidian can do. */
    override fun deleteIfUnchanged(expected: Note): Boolean = toTrash(expected) != null

    @Synchronized
    override fun toTrash(expected: Note): String? {
        val path = unchanged(expected) ?: return null
        val target = free(trash.apply { mkdirs() }, expected.title)
        cache.remove(path)
        return if (File(root, path).renameTo(target)) target.name else null
    }

    @Synchronized
    override fun copyToTrash(expected: Note): String? {
        val path = unchanged(expected) ?: return null
        val target = free(trash.apply { mkdirs() }, expected.title)
        File(root, path).copyTo(target)
        return target.name
    }

    override fun inTrash(name: String): Boolean = File(trash, name).isFile

    @Synchronized
    override fun takeBack(id: Long, name: String, replace: Boolean): Boolean {
        val path = ids.pathOf(id) ?: return false
        val file = File(root, path)
        if (!inTrash(name) || file.exists() && !replace) return false
        file.parentFile?.mkdirs()
        cache.remove(path)
        return File(trash, name).renameTo(file)
    }

    private val trash get() = File(root, ".trash")

    private fun unchanged(expected: Note): String? {
        val path = ids.pathOf(expected.id) ?: return null
        val note = load(path, fresh = true)?.note ?: return null
        return path.takeIf { note.title == expected.title && note.body == expected.body }
    }

    /** Also looks into canvases, which refer to notes by file name. */
    @Synchronized
    override fun linked(): Set<String> = super.linked() + root.walkTopDown()
        .onEnter { it == root || !it.name.startsWith(".") }
        .filter { it.isFile && it.extension.lowercase() in setOf("canvas", "base") && it.length() <= MAX_BYTES }
        .flatMap { file -> Regex("\"file\"\\s*:\\s*\"([^\"]+)\\.md\"").findAll(file.readText()).map { it.groupValues[1].substringAfterLast('/').lowercase() } }

    private fun load(path: String, fresh: Boolean = false): Read? {
        val file = File(root, path)
        if (!file.isFile) return null
        val time = file.lastModified()
        val size = file.length()
        if (!fresh) cache[path]?.let { if (it.note.updatedAt == time && it.size == size) return it }
        val bytes = try {
            file.readBytes()
        } catch (_: IOException) {
            return null
        }
        // A file in another encoding can be read, more or less. Writing it back would spoil its letters for good.
        val strict = try { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() } catch (_: java.nio.charset.CharacterCodingException) { null }
        val raw = strict ?: bytes.decodeToString()
        // A file that mixes both kinds of line ends stays as it is.
        val crlf = raw.contains("\r\n") && !Regex("(?<!\r)\n").containsMatchIn(raw)
        val text = if (crlf) raw.replace("\r\n", "\n") else raw
        val head = Created.headOf(text)
        val note = Note(ids.idOf(path), file.nameWithoutExtension, text.drop(head.length).removeSuffix("\n"), time, File(path).parent.orEmpty(), Created.of(text))
        return Read(note, head, size, crlf, text.length > head.length && text.endsWith("\n"), strict != null).also { cache[path] = it }
    }

    private fun encode(body: String, read: Read): String {
        val text = read.head + if (read.endsWithNewline) body + "\n" else body
        return if (read.crlf) text.replace("\n", "\r\n") else text
    }

    /** Writes beside the file and then renames, so a crash can't leave half a note. */
    private fun write(file: File, text: String) {
        val temporary = File(file.parentFile, ".${file.name}.tmp")
        try {
            temporary.writeText(text)
            if (!temporary.renameTo(file)) throw IOException("The note could not be written to the vault")
        } finally {
            temporary.delete()
        }
    }

    private fun path(file: File) = file.relativeTo(root).path

    private fun free(folder: File, name: String): File =
        generateSequence(1) { it + 1 }.map { File(folder, if (it == 1) "$name.md" else "$name $it.md") }.first { !it.exists() }

    companion object {
        private const val MAX_BYTES = 1_000_000L

        /** Leaves out what Android, or links in Obsidian, can't have in a file name. */
        fun fileName(title: String): String =
            title.replace(Regex("[\\\\/:*?\"<>|#^\\[\\]\\p{Cntrl}]+"), " ").replace(Regex("\\s+"), " ").trim(' ', '.').take(80).trim().ifEmpty { "Note" }

        /** Folders with an .obsidian folder inside. */
        fun find(storage: File): List<File> =
            storage.walkTopDown().maxDepth(5)
                .onEnter { it == storage || (!it.name.startsWith(".") && it != File(storage, "Android")) }
                .filter { it.isDirectory && File(it, ".obsidian").isDirectory }
                .sortedByDescending { File(it, ".obsidian").lastModified() }
                .toList()
    }
}
