package dev.noteschat.llm

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import java.io.File

/** Gemma 4 E4B (instruction tuned), pinned to one published revision, and its one-time download. */
class ModelFile(private val context: Context) {
    private val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val prefs = context.getSharedPreferences("model", Context.MODE_PRIVATE)
    private val dir: File get() = checkNotNull(context.getExternalFilesDir(FOLDER)) { "Phone storage is not available" }
    private val part: File get() = File(dir, "$NAME.part")

    val file: File get() = File(dir, NAME)
    val isReady: Boolean get() = file.length() == SIZE_BYTES

    sealed interface Status {
        data object None : Status
        data class Running(val bytes: Long, val note: String?) : Status
        data object Done : Status
        data class Failed(val message: String) : Status
    }

    fun start(allowMobileData: Boolean) {
        cancel()
        val free = StatFs(dir.path).availableBytes
        val needed = SIZE_BYTES + 1_000_000_000
        check(free >= needed) { "Free up ${"%.1f".format((needed - free) / 1e9)} GB of storage first" }
        val request = DownloadManager.Request(Uri.parse(URL))
            .setTitle("Gemma 4 E4B for Notes Chat")
            .setAllowedOverMetered(allowMobileData)
            .setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(context, FOLDER, part.name)
        prefs.edit().putLong(KEY, manager.enqueue(request)).commit()
    }

    fun cancel() {
        val id = prefs.getLong(KEY, -1)
        if (id != -1L) manager.remove(id)
        prefs.edit().remove(KEY).commit()
        part.delete()
    }

    fun delete() {
        cancel()
        // Also removes the compiled GPU cache that the runtime keeps beside the model.
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }

    /** Reads progress. When the download has finished, checks the file and moves it into place. */
    fun poll(): Status {
        if (isReady) return Status.Done
        val id = prefs.getLong(KEY, -1)
        if (id == -1L) return Status.None
        manager.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (!c.moveToFirst()) return failed("The download was cancelled")
            fun long(name: String) = c.getLong(c.getColumnIndexOrThrow(name))
            val bytes = long(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR).coerceAtLeast(0)
            val reason = long(DownloadManager.COLUMN_REASON).toInt()
            return when (long(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> finish()
                DownloadManager.STATUS_FAILED -> failed(
                    if (reason == DownloadManager.ERROR_INSUFFICIENT_SPACE) "The phone ran out of storage"
                    else "The download failed (code $reason)",
                )
                DownloadManager.STATUS_PAUSED -> Status.Running(
                    bytes,
                    if (reason == DownloadManager.PAUSED_QUEUED_FOR_WIFI) "Waiting for Wi-Fi" else "Waiting for the network",
                )
                else -> Status.Running(bytes, null)
            }
        }
    }

    private fun finish(): Status {
        if (part.length() != SIZE_BYTES || !hasModelHeader(part)) {
            return failed("The downloaded file is not the expected model")
        }
        if (!part.renameTo(file)) return failed("The model could not be moved into place")
        prefs.edit().remove(KEY).commit()
        return Status.Done
    }

    private fun hasModelHeader(f: File): Boolean = f.inputStream().use { input ->
        val header = ByteArray(8)
        input.read(header) == 8 && String(header, Charsets.US_ASCII) == "LITERTLM"
    }

    private fun failed(message: String): Status {
        cancel()
        return Status.Failed(message)
    }

    companion object {
        const val SIZE_BYTES = 3_659_530_240L
        private const val NAME = "gemma-4-E4B-it.litertlm"
        private const val FOLDER = "model"
        private const val KEY = "download"
        private const val URL = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/" +
            "28299f30ee4d43294517a4ac93abd6163412f07f/$NAME?download=true"
    }
}
