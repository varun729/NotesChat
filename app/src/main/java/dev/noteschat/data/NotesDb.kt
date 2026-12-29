package dev.noteschat.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.noteschat.core.Created
import dev.noteschat.core.EditableNotes
import dev.noteschat.core.Entry
import dev.noteschat.core.EventLink
import dev.noteschat.core.EventLinks
import dev.noteschat.core.Log
import dev.noteschat.core.Note
import dev.noteschat.core.PathIds
import java.time.LocalDateTime

class NotesDb(context: Context) : SQLiteOpenHelper(context, "notes.db", null, 5), EditableNotes, PathIds {

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, " +
                "body TEXT NOT NULL, updated_at INTEGER NOT NULL, created TEXT)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, from_user INTEGER NOT NULL, " +
                "text TEXT NOT NULL, cards TEXT NOT NULL, created_at INTEGER NOT NULL, new_task INTEGER NOT NULL DEFAULT 0)",
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS files (id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT NOT NULL UNIQUE)")
        db.execSQL("CREATE TABLE IF NOT EXISTS trash (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, body TEXT NOT NULL, created TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS links (event INTEGER PRIMARY KEY, note INTEGER NOT NULL, line TEXT NOT NULL, title TEXT NOT NULL, start TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        fun columns(table: String) = db.rawQuery("PRAGMA table_info($table)", null).rows { getString(1) }
        for (table in listOf("notes", "trash")) if ("created" !in columns(table)) db.execSQL("ALTER TABLE $table ADD COLUMN created TEXT")
        if ("new_task" !in columns("messages")) db.execSQL("ALTER TABLE messages ADD COLUMN new_task INTEGER NOT NULL DEFAULT 0")
    }

    // Notes, as long as no vault is chosen

    override fun all(): List<Note> =
        readableDatabase.rawQuery("SELECT id, title, body, updated_at, created FROM notes ORDER BY updated_at DESC", null)
            .rows { note() }

    override fun get(id: Long): Note? =
        readableDatabase.rawQuery("SELECT id, title, body, updated_at, created FROM notes WHERE id = ?", arrayOf("$id"))
            .rows { note() }.firstOrNull()

    override fun create(title: String, body: String): Note = create(title, body, Created.now())

    override fun create(title: String, body: String, created: LocalDateTime?): Note {
        val now = System.currentTimeMillis()
        val id = writableDatabase.insertOrThrow("notes", null, values(title, body, now).apply { put("created", created?.toString()) })
        return Note(id, title, body, now, created = created)
    }

    override fun append(id: Long, text: String): Note? {
        writableDatabase.execSQL(
            "UPDATE notes SET body = CASE WHEN body = '' THEN ? ELSE body || char(10) || ? END, updated_at = ? WHERE id = ?",
            arrayOf<Any>(text, text, System.currentTimeMillis(), id),
        )
        return get(id)
    }

    override fun replaceIfUnchanged(expected: Note, title: String, body: String): Boolean =
        writableDatabase.update("notes", values(title, body), UNCHANGED, expected.key()) == 1

    override fun deleteIfUnchanged(expected: Note): Boolean =
        writableDatabase.delete("notes", UNCHANGED, expected.key()) == 1

    override fun toTrash(expected: Note): String? = atOnce {
        copyToTrash(expected)?.takeIf { deleteIfUnchanged(expected) }
    }

    override fun copyToTrash(expected: Note): String? {
        val now = get(expected.id) ?: return null
        if (now.title != expected.title || now.body != expected.body) return null
        return "${writableDatabase.insertOrThrow("trash", null, values(now.title, now.body, null).apply { put("created", now.created?.toString()) })}"
    }

    override fun inTrash(name: String): Boolean = trashed(name) != null

    override fun takeBack(id: Long, name: String, replace: Boolean): Boolean = atOnce {
        val (title, body, created) = trashed(name) ?: return@atOnce false
        if (get(id) != null && !replace) return@atOnce false
        writableDatabase.replaceOrThrow("notes", null, values(title, body).apply { put("id", id); put("created", created) })
        writableDatabase.delete("trash", "id = ?", arrayOf(name))
        true
    }

    private fun trashed(name: String): Triple<String, String, String?>? =
        readableDatabase.rawQuery("SELECT title, body, created FROM trash WHERE id = ?", arrayOf(name)).rows { Triple(getString(0), getString(1), getString(2)) }.firstOrNull()

    private fun values(title: String, body: String, time: Long? = System.currentTimeMillis()) = ContentValues().apply {
        put("title", title)
        put("body", body)
        if (time != null) put("updated_at", time)
    }

    private fun <T> atOnce(work: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            return work().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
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

    /** Which line belongs to which calendar entry. */
    val links = object : EventLinks {
        override fun all(): List<EventLink> =
            readableDatabase.rawQuery("SELECT event, note, line, title, start FROM links ORDER BY start", null)
                .rows { EventLink(getLong(0), getLong(1), getString(2), getString(3), Entry.restore(getString(4)), allDay = 'T' in getString(4)) }

        override fun put(link: EventLink) {
            writableDatabase.replaceOrThrow("links", null, ContentValues().apply {
                put("event", link.event)
                put("note", link.note)
                put("line", link.line)
                put("title", link.title)
                put("start", Entry.store(link.start, day = link.allDay))
            })
        }

        override fun remove(event: Long) {
            writableDatabase.delete("links", "event = ?", arrayOf("$event"))
        }
    }

    // Chat history

    fun messages(limit: Int): List<ChatMessage> =
        readableDatabase.rawQuery("SELECT id FROM messages ORDER BY id DESC LIMIT $limit", null).rows { getLong(0) }.reversed().mapNotNull(::message)

    /** One by one, because a single row that can't be read must not take the others with it. */
    private fun message(id: Long): ChatMessage? = try {
        readableDatabase.rawQuery("SELECT id, from_user, text, cards, created_at, new_task FROM messages WHERE id = ?", arrayOf("$id")).rows {
            val (cards, bad) = CardJson.decodeAll(getString(3))
            ChatMessage(getLong(0), getInt(1) == 1, getString(2) + if (bad == 0) "" else "\n\n(Something here can't be shown any more.)", cards, getLong(4), getInt(5) == 1)
        }.firstOrNull()
    } catch (e: RuntimeException) {
        Log.e("NotesDb", "Message $id can't be read", e)
        null
    }

    fun insertMessage(fromUser: Boolean, text: String, newTask: Boolean = false): ChatMessage {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("from_user", if (fromUser) 1 else 0)
            put("text", text)
            put("cards", "[]")
            put("created_at", now)
            put("new_task", if (newTask) 1 else 0)
        }
        return ChatMessage(writableDatabase.insertOrThrow("messages", null, values), fromUser, text, emptyList(), now, newTask)
    }

    fun updateMessage(message: ChatMessage) {
        val values = ContentValues().apply {
            put("text", message.text)
            put("cards", CardJson.encode(message.cards))
        }
        writableDatabase.update("messages", values, "id = ?", arrayOf("${message.id}"))
    }

    /** Also empties the trash, which only serves the Undo of a card in the chat. */
    fun clearMessages() {
        writableDatabase.delete("messages", null, null)
        writableDatabase.delete("trash", null, null)
    }

    private fun Note.key() = arrayOf("$id", title, body)

    private fun Cursor.note() = Note(getLong(0), getString(1), getString(2), getLong(3), created = getString(4)?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() })

    private fun <T> Cursor.rows(read: Cursor.() -> T): List<T> = use {
        buildList { while (moveToNext()) add(read()) }
    }

    private companion object {
        const val UNCHANGED = "id = ? AND title = ? AND body = ?"
    }
}
