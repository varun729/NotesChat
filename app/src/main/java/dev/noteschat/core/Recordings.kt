package dev.noteschat.core

import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Sound files and photos that belong to notes. A note holds a link on a line of its own, in the form that Obsidian
 * plays or shows: `![[Voice 2026-12-25 200612.wav]]` or `![[Photo 2026-12-25 200612.jpg]]`. In a vault, a file that the user has moved is still found by
 * its name, and removed files go to its .trash folder.
 */
class Recordings private constructor(private val sounds: File, private val photos: File, private val vault: File?, private val trash: File?) {

    private fun folder(name: String) = if (isPhoto(name)) photos else sounds

    /** Moves [sound] here and returns the link for the note. */
    fun save(sound: File): String = copy(sound).also { sound.delete() }

    /** Copies [sound] here and returns the link for the note. */
    fun copy(sound: File): String {
        // Else a vault that was moved away would come back as an empty folder.
        if (vault?.isDirectory == false) throw IOException("The Obsidian vault can't be opened")
        val folder = folder(sound.name)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The folder ${folder.name} could not be created")
        val target = free(folder, sound.name)
        val temporary = File(folder, ".${target.name}.tmp")
        try {
            sound.copyTo(temporary, overwrite = true)
            if (!temporary.renameTo(target)) throw IOException("${sound.name} could not be saved")
        } finally {
            temporary.delete()
        }
        return "![[${target.name}]]"
    }

    fun find(name: String): File? = File(folder(name), name).takeIf { it.isFile }
        ?: vault?.walkTopDown()?.onEnter { it == vault || !it.name.startsWith(".") }?.firstOrNull { it.name == name && it.isFile }

    /** Call only after the user confirmed deleting this recording. Returns whether it is gone. */
    fun remove(name: String): Boolean {
        val file = find(name) ?: return true
        if (trash == null) return file.delete()
        trash.mkdirs()
        return file.renameTo(free(trash, name))
    }

    private fun free(folder: File, name: String): File {
        val stem = name.substringBeforeLast('.')
        val end = name.substringAfterLast('.')
        return generateSequence(1) { it + 1 }.map { File(folder, if (it == 1) name else "$stem $it.$end") }.first { !it.exists() }
    }

    companion object {
        fun inVault(vault: File) = Recordings(File(vault, "Recordings"), File(vault, "Images"), vault, File(vault, ".trash"))

        /** For those kept in the app, as long as no vault is chosen. */
        fun inApp(files: File) = Recordings(File(files, "recordings"), File(files, "images"), null, null)

        /** All that the app itself keeps. */
        fun allInApp(files: File): List<File> = listOf("recordings", "images").flatMap { folder -> File(files, folder).listFiles { f -> f.isFile && isLink("![[${f.name}]]") }.orEmpty().toList() }

        const val MAX_SECONDS = 30
        private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HHmmss")
        private const val STAMP = "\\d{4}-\\d{2}-\\d{2} \\d{6}(?: \\d+)?"
        private val link = Regex("!\\[\\[(Voice $STAMP\\.wav|Photo $STAMP\\.jpg)]](?: (\\d{1,2} \\w{3} \\d{4}, \\d{1,2}:\\d{2} [ap]m))?")

        fun fileName(now: LocalDateTime) = "Voice ${now.format(time)}.wav"

        fun photoName(now: LocalDateTime) = "Photo ${now.format(time)}.jpg"

        fun isPhoto(name: String) = name.endsWith(".jpg")

        /** The names of the recordings and photos linked in [text]. */
        fun isLink(line: String): Boolean = names(line).isNotEmpty()

        fun names(text: String): List<String> = link.findAll(text).map { it.groupValues[1] }.toList()

        /** The link of a photo with the time when it was saved, which Obsidian shows beside it. */
        fun withTime(link: String, at: LocalDateTime) = "$link ${Created.describe(at)}"

        /** The time beside the link in [line], if there is one. */
        fun time(line: String): String? = link.find(line)?.groupValues?.get(2)?.ifEmpty { null }

        /** The text with something else in place of each link and its time, which is of no use to the model. */
        fun describe(text: String, words: String? = null): String =
            link.replace(text) { words ?: if (isPhoto(it.groupValues[1])) "(photo)" else "(voice recording)" }

        fun seconds(sound: File): Int = ((sound.length() - 44).coerceAtLeast(0) / (2 * Speech.RATE)).toInt()
    }
}
