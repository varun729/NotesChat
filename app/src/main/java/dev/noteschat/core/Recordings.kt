package dev.noteschat.core

import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Sound files that belong to notes. A note holds a link on a line of its own, in the form that Obsidian
 * plays: `![[Voice 2026-12-25 200612.wav]]`. In a vault, a file that the user has moved is still found by
 * its name, and removed files go to [trash].
 */
class Recordings(private val folder: File, private val vault: File? = null, private val trash: File? = null) {

    /** Moves [sound] here and returns the link for the note. */
    fun save(sound: File): String {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The recordings folder could not be created")
        val target = free(folder, sound.name)
        val temporary = File(folder, ".${target.name}.tmp")
        try {
            sound.copyTo(temporary, overwrite = true)
            if (!temporary.renameTo(target)) throw IOException("The recording could not be saved")
        } finally {
            temporary.delete()
        }
        sound.delete()
        return "![[${target.name}]]"
    }

    fun find(name: String): File? = File(folder, name).takeIf { it.isFile }
        ?: vault?.walkTopDown()?.onEnter { it == vault || !it.name.startsWith(".") }?.firstOrNull { it.name == name && it.isFile }

    /** Call only after the user confirmed deleting this recording. Returns whether it is gone. */
    fun remove(name: String): Boolean {
        val file = find(name) ?: return true
        if (trash == null) return file.delete()
        trash.mkdirs()
        return file.renameTo(free(trash, name))
    }

    private fun free(folder: File, name: String): File {
        val stem = name.removeSuffix(".wav")
        return generateSequence(1) { it + 1 }.map { File(folder, if (it == 1) name else "$stem $it.wav") }.first { !it.exists() }
    }

    companion object {
        const val MAX_SECONDS = 30
        private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HHmmss")
        private val link = Regex("!\\[\\[(Voice \\d{4}-\\d{2}-\\d{2} \\d{6}(?: \\d+)?\\.wav)]]")

        fun fileName(now: LocalDateTime) = "Voice ${now.format(time)}.wav"

        /** The names of the recordings linked in [text]. */
        fun isLink(line: String): Boolean = names(line).isNotEmpty()

        fun names(text: String): List<String> = link.findAll(text).map { it.groupValues[1] }.toList()

        /** The text with something else in place of each link. */
        fun describe(text: String, words: String = "(voice recording)"): String = link.replace(text, words)

        fun seconds(sound: File): Int = ((sound.length() - 44).coerceAtLeast(0) / (2 * Speech.RATE)).toInt()
    }
}
