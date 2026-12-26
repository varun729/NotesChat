package dev.noteschat.llm

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import java.io.File

/** A model, pinned to one published revision, and its one-time download. */
class ModelFile private constructor(
    private val context: Context,
    private val title: String,
    private val repository: String,
    private val name: String,
    val size: Long,
    private val folder: String,
    private val key: String,
) {
    private val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val prefs = context.getSharedPreferences("model", Context.MODE_PRIVATE)
    private val dir: File get() = checkNotNull(context.getExternalFilesDir(folder)) { "Phone storage is not available" }
    private val part: File get() = File(dir, "$name.part")

    val file: File get() = File(dir, name)
    val isReady: Boolean get() = file.length() == size

    sealed interface Status {
        data object None : Status
        data class Running(val bytes: Long, val note: String?) : Status
        data object Done : Status
        data class Failed(val message: String) : Status
    }

    fun start(allowMobileData: Boolean) {
        cancel()
        val free = StatFs(dir.path).availableBytes
        val needed = size + maxOf(200_000_000, size / 4)
        check(free >= needed) { "Free up ${"%.1f".format((needed - free) / 1e9)} GB of storage first" }
        val request = DownloadManager.Request(Uri.parse("https://huggingface.co/litert-community/$repository/$name?download=true"))
            .setTitle("$title for Notes Chat")
            .setAllowedOverMetered(allowMobileData)
            .setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(context, folder, part.name)
        prefs.edit().putLong(key, manager.enqueue(request)).commit()
    }

    fun cancel() {
        val id = prefs.getLong(key, -1)
        if (id != -1L) manager.remove(id)
        prefs.edit().remove(key).commit()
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
        val id = prefs.getLong(key, -1)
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
        if (part.length() != size || !hasModelHeader(part)) {
            return failed("The downloaded file is not the expected model")
        }
        if (!part.renameTo(file)) return failed("The model could not be moved into place")
        prefs.edit().remove(key).commit()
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
        fun of(model: LocalModel, context: Context) = when (model) {
            LocalModel.GEMMA -> gemma(context)
            LocalModel.BOLT -> ModelFile(
                context, "Nemotron 3.5 Bolt E4B", "NVIDIA-Nemotron-3.5-Bolt-E4B/resolve/777178cf4358fa0f687ef091d57cd9f7b76d9d60",
                "NVIDIA-Nemotron-3.5-Bolt-E4B_int4.litertlm", 4_404_805_632L, "bolt", "bolt",
            )
        }

        private fun gemma(context: Context) = ModelFile(
            context, "Gemma 4 E4B", "gemma-4-E4B-it-litert-lm/resolve/28299f30ee4d43294517a4ac93abd6163412f07f",
            "gemma-4-E4B-it.litertlm", 3_659_530_240L, "model", "download",
        )

        /** EmbeddingGemma 2, which compares texts by meaning. */
        fun meaning(context: Context) = ModelFile(
            context, "EmbeddingGemma 2", "embeddinggemma-2-text-270m-litert-lm/resolve/9be6e8b90982095dc05c2bd162e4b954ee4dbac7",
            "embeddinggemma-2-text-270m.litertlm", 164_626_432L, "meaning", "meaning",
        )
    }
}
