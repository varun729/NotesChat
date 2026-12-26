package dev.noteschat.data

import android.content.Context
import dev.noteschat.core.Consolidation
import dev.noteschat.core.Note
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** The notes as they were before joining, in the app's own storage, until the chat is cleared. */
class UndoFile(context: Context, id: String) {
    private val file = File(folder(context).apply { mkdirs() }, "$id.json")

    fun add(before: Consolidation.Before) {
        val all = (read() + before).map { b ->
            JSONObject().put("keep", encode(b.keep)).put("joined", b.joined).put("merged", JSONArray(b.merged.map(::encode)))
        }
        val temporary = File(file.path + ".tmp")
        temporary.writeText(JSONArray(all).toString())
        check(temporary.renameTo(file)) { "The state before the change could not be stored" }
    }

    fun read(): List<Consolidation.Before> {
        if (!file.isFile) return emptyList()
        val all = JSONArray(file.readText())
        return (0 until all.length()).map { i ->
            val o = all.getJSONObject(i)
            val merged = o.getJSONArray("merged")
            Consolidation.Before(decode(o.getJSONObject("keep")), o.getString("joined"), (0 until merged.length()).map { decode(merged.getJSONObject(it)) })
        }
    }

    private fun encode(n: Note) = JSONObject().put("id", n.id).put("title", n.title).put("body", n.body).put("at", n.updatedAt).put("folder", n.folder)
    private fun decode(o: JSONObject) = Note(o.getLong("id"), o.getString("title"), o.getString("body"), o.getLong("at"), o.getString("folder"))

    companion object {
        private fun folder(context: Context) = File(context.filesDir, "undo")
        fun clear(context: Context) {
            folder(context).deleteRecursively()
        }
    }
}
