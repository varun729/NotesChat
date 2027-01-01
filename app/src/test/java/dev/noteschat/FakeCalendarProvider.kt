package dev.noteschat

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri

/** The parts of Android's calendar storage that the app uses, with the real column names. */
class FakeCalendarProvider : ContentProvider() {
    val db: SQLiteDatabase = SQLiteDatabase.create(null).apply {
        execSQL("CREATE TABLE calendars (_id INTEGER PRIMARY KEY, calendar_displayName TEXT, account_name TEXT, account_type TEXT, calendar_access_level INTEGER, visible INTEGER)")
        execSQL(
            "CREATE TABLE raw (_id INTEGER PRIMARY KEY, calendar_id INTEGER, title TEXT, dtstart INTEGER, dtend INTEGER, allDay INTEGER, eventLocation TEXT, " +
                "rrule TEXT, rdate TEXT, duration TEXT, availability INTEGER, original_id INTEGER, original_sync_id TEXT, eventTimezone TEXT, deleted INTEGER DEFAULT 0)",
        )
        execSQL("CREATE TABLE reminders (_id INTEGER PRIMARY KEY, event_id INTEGER, minutes INTEGER, method INTEGER)")
        execSQL("CREATE VIEW events AS SELECT raw.*, calendar_displayName, visible FROM raw JOIN calendars ON calendars._id = calendar_id")
        execSQL("CREATE VIEW instances AS SELECT events.*, _id AS event_id, dtstart AS begin, coalesce(dtend, dtstart + 3600000) AS end FROM events WHERE deleted = 0")
    }

    fun calendar(id: Long, name: String, account: String, type: String, level: Int = 700, visible: Int = 1) =
        db.execSQL("INSERT INTO calendars VALUES (?, ?, ?, ?, ?, ?)", arrayOf(id, name, account, type, level, visible))

    override fun onCreate() = true

    override fun query(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?): Cursor {
        val path = uri.pathSegments
        if (path[0] != "instances") return db.query(path[0], columns, where, args, null, null, order)
        val inTime = "begin <= ${path[3]} AND end >= ${path[2]}"
        return db.query("instances", columns, if (where == null) inTime else "($where) AND $inTime", args, null, null, order)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri =
        ContentUris.withAppendedId(uri, db.insertOrThrow(if (uri.pathSegments[0] == "events") "raw" else uri.pathSegments[0], null, values))

    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?): Int =
        db.update("raw", values, "_id = ?", arrayOf(uri.lastPathSegment!!))

    override fun delete(uri: Uri, where: String?, args: Array<String>?): Int =
        if (uri.pathSegments[0] == "events") db.delete("raw", "_id = ?", arrayOf(uri.lastPathSegment!!)) else db.delete(uri.pathSegments[0], where, args)

    override fun getType(uri: Uri): String? = null
}
