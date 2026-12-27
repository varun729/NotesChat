package dev.noteschat.data

import dev.noteschat.core.Log
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Keeps the newest logs, at most [max] bytes in [parts] files. When they are full, the oldest file goes. */
class LogFiles(private val folder: File, private val max: Long = 100_000_000, private val parts: Int = 10) : Log.Sink {
    private var current: File? = null
    private var stream: FileOutputStream? = null
    private var written = 0L

    /** Oldest first. */
    private fun files(): List<File> = folder.listFiles().orEmpty()
        .mapNotNull { f -> NAME.matchEntire(f.name)?.let { it.groupValues[1].toLong() to f } }.sortedBy { it.first }.map { it.second }

    val size: Long @Synchronized get() = files().sumOf { it.length() }

    override fun write(level: Char, tag: String, text: String, error: Throwable?) {
        val all = text + if (error == null) "" else "\n" + error.stackTraceToString()
        val shown = if (all.length > MAX_ENTRY) all.take(MAX_ENTRY) + "… (${all.length} characters)" else all
        append("${LocalDateTime.now().format(TIME)} $level/$tag: ${shown.replace("\n", "\n    ")}\n".toByteArray())
    }

    @Synchronized private fun append(bytes: ByteArray) {
        val limit = max / parts
        if (stream == null || written + bytes.size > limit) next(bytes.size, limit)
        // Not buffered, so that the last lines before a crash are there too.
        stream!!.write(bytes)
        written += bytes.size
    }

    /** Goes on with the newest file if it has room, or starts one and removes the oldest. */
    private fun next(bytes: Int, limit: Long) {
        close()
        folder.mkdirs()
        val old = files()
        val last = old.lastOrNull()
        val file = if (last != null && last != current && last.length() + bytes <= limit) last
        else {
            old.dropLast(parts - 1).forEach { it.delete() }
            File(folder, "log-%06d.txt".format((last?.let { NAME.matchEntire(it.name)!!.groupValues[1].toLong() } ?: 0) + 1))
        }
        stream = FileOutputStream(file, true)
        written = file.length()
        current = file
    }

    private fun close() {
        runCatching { stream?.close() }
        stream = null
    }

    @Synchronized fun delete() {
        close()
        current = null
        files().forEach { it.delete() }
    }

    /** Writes a zip with all logs, and with [extra] files made on the spot. New lines can be written meanwhile. */
    fun zip(out: OutputStream, extra: Map<String, String> = emptyMap()) = ZipOutputStream(out).use { zip ->
        for (file in synchronized(this) { files() }) {
            // The oldest one may be removed at this very moment.
            val source = try { file.inputStream() } catch (_: java.io.FileNotFoundException) { continue }
            zip.putNextEntry(ZipEntry(file.name))
            source.use { it.copyTo(zip) }
            zip.closeEntry()
        }
        for ((name, text) in extra) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
    }

    private companion object {
        val NAME = Regex("log-(\\d+)\\.txt")
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
        const val MAX_ENTRY = 20_000
    }
}
