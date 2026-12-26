package dev.noteschat.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.noteschat.core.EditableNotes
import dev.noteschat.core.Note
import dev.noteschat.core.PathIds

class NotesDb(context: Context) : SQLiteOpenHelper(context, "notes.db", null, 1), EditableNotes, PathIds {

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, " +
                "body TEXT NOT NULL, updated_at INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, from_user INTEGER NOT NULL, " +
                "text TEXT NOT NULL, cards TEXT NOT NULL, created_at INTEGER NOT NULL)",
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS files (id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT NOT NULL UNIQUE)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    // Notes

    override fun all(): List<Note> =
        readableDatabase.rawQuery("SELECT id, title, body, updated_at FROM notes ORDER BY updated_at DESC", null)
            .rows { note() }

    override fun get(id: Long): Note? =
        readableDatabase.rawQuery("SELECT id, title, body, updated_at FROM notes WHERE id = ?", arrayOf("$id"))
            .rows { note() }.firstOrNull()

    override fun create(title: String, body: String): Note {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("title", title)
            put("body", body)
            put("updated_at", now)
        }
        return Note(writableDatabase.insertOrThrow("notes", null, values), title, body, now)
    }

    override fun append(id: Long, text: String): Note? {
        writableDatabase.execSQL(
            "UPDATE notes SET body = CASE WHEN body = '' THEN ? ELSE body || char(10) || ? END, updated_at = ? WHERE id = ?",
            arrayOf<Any>(text, text, System.currentTimeMillis(), id),
        )
        return get(id)
    }

    override fun replaceIfUnchanged(expected: Note, title: String, body: String): Boolean {
        val values = ContentValues().apply {
            put("title", title)
            put("body", body)
            put("updated_at", System.currentTimeMillis())
        }
        return writableDatabase.update("notes", values, UNCHANGED, expected.key()) == 1
    }

    override fun deleteIfUnchanged(expected: Note): Boolean =
        writableDatabase.delete("notes", UNCHANGED, expected.key()) == 1

    override fun restore(note: Note): Boolean {
        val values = ContentValues().apply {
            put("id", note.id)
            put("title", note.title)
            put("body", note.body)
            put("updated_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("notes", null, values) != -1L
    }

    // Numbers for the files of an Obsidian vault

    override fun idOf(path: String): Long {
        fun find() = readableDatabase.rawQuery("SELECT id FROM files WHERE path = ?", arrayOf(path)).rows { getLong(0) }.firstOrNull()
        return find() ?: writableDatabase.insertOrThrow("files", null, ContentValues().apply { put("path", path) })
    }

    override fun pathOf(id: Long): String? =
        readableDatabase.rawQuery("SELECT path FROM files WHERE id = ?", arrayOf("$id")).rows { getString(0) }.firstOrNull()

    override fun moved(from: String, to: String) {
        writableDatabase.delete("files", "path = ?", arrayOf(to))
        writableDatabase.update("files", ContentValues().apply { put("path", to) }, "path = ?", arrayOf(from))
    }

    fun forgetFiles() {
        writableDatabase.delete("files", null, null)
    }

    // Chat history

    fun messages(limit: Int): List<ChatMessage> =
        readableDatabase.rawQuery(
            "SELECT id, from_user, text, cards, created_at FROM messages ORDER BY id DESC LIMIT $limit", null,
        ).rows {
            ChatMessage(getLong(0), getInt(1) == 1, getString(2), CardJson.decode(getString(3)), getLong(4))
        }.reversed()

    fun insertMessage(fromUser: Boolean, text: String): ChatMessage {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("from_user", if (fromUser) 1 else 0)
            put("text", text)
            put("cards", "[]")
            put("created_at", now)
        }
        return ChatMessage(writableDatabase.insertOrThrow("messages", null, values), fromUser, text, emptyList(), now)
    }

    fun updateMessage(message: ChatMessage) {
        val values = ContentValues().apply {
            put("text", message.text)
            put("cards", CardJson.encode(message.cards))
        }
        writableDatabase.update("messages", values, "id = ?", arrayOf("${message.id}"))
    }

    fun clearMessages() {
        writableDatabase.delete("messages", null, null)
    }

    private fun Note.key() = arrayOf("$id", title, body)

    private fun Cursor.note() = Note(getLong(0), getString(1), getString(2), getLong(3))

    private fun <T> Cursor.rows(read: Cursor.() -> T): List<T> = use {
        buildList { while (moveToNext()) add(read()) }
    }

    private companion object {
        const val UNCHANGED = "id = ? AND title = ? AND body = ?"
    }
}
