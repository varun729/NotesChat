package dev.noteschat.data

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import dev.noteschat.core.EditableAgenda
import dev.noteschat.core.Entry
import dev.noteschat.core.Log
import dev.noteschat.core.Repeat
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The calendar storage that Samsung Calendar and other calendar apps share. It reads every calendar that is
 * switched on there, and writes only to the one named [Entry.NAME]. An app can't create a calendar in a
 * Google account, so the user makes that one.
 */
class PhoneCalendar(private val context: Context) : EditableAgenda {
    /** Without [shown], the user has switched it off in the calendar app, and Android gives no alerts for it. */
    data class Own(val id: Long, val account: String, val shown: Boolean)

    val allowed: Boolean
        get() = PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Entries go in only while the calendar is there and switched on. Otherwise nobody would be alerted. */
    override val open: Boolean get() = own()?.shown == true

    /** The calendar to write to, preferably one that Google syncs. Null if there is none yet. */
    fun own(): Own? {
        if (!allowed) return null
        return query(
            Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE, Calendars.VISIBLE),
            "${Calendars.CALENDAR_DISPLAY_NAME} = ? COLLATE NOCASE AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
            arrayOf(Entry.NAME, "${Calendars.CAL_ACCESS_CONTRIBUTOR}"), Calendars._ID,
        ) { Own(getLong(0), getString(1).orEmpty(), getInt(3) == 1) to getString(2) }.minByOrNull { if (it.second == GOOGLE) 0 else 1 }?.first
    }

    override fun between(from: LocalDateTime, to: LocalDateTime): List<Entry> {
        if (!allowed) throw SecurityException("The calendar permission is missing")
        val own = own()?.id
        val uri = Instances.CONTENT_URI.buildUpon().let {
            // All-day events lie in UTC, so the search is a day wider on both sides and then exact below.
            ContentUris.appendId(it, millis(from.minusDays(1)))
            ContentUris.appendId(it, millis(to.plusDays(1)))
            it.build()
        }
        return query(
            uri,
            arrayOf(
                Instances.EVENT_ID, Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.EVENT_LOCATION,
                Instances.CALENDAR_ID, Instances.CALENDAR_DISPLAY_NAME, Instances.RRULE, Instances.RDATE, Instances.AVAILABILITY,
            ),
            "${Instances.VISIBLE} = 1 OR ${Instances.CALENDAR_ID} = ?", arrayOf("${own ?: -1}"), Instances.BEGIN,
        ) { entry(own) }.filter { it.start < to && it.end > from || it.start == from }.sortedBy { it.start }
    }

    override fun get(id: Long): Entry? {
        if (!allowed) return null
        val own = own()?.id
        return query(
            Events.CONTENT_URI,
            arrayOf(
                Events._ID, Events.TITLE, Events.DTSTART, Events.DTEND, Events.ALL_DAY, Events.EVENT_LOCATION,
                Events.CALENDAR_ID, Events.CALENDAR_DISPLAY_NAME, Events.RRULE, Events.RDATE, Events.AVAILABILITY,
                Events.ORIGINAL_ID, Events.ORIGINAL_SYNC_ID, Events.DURATION,
            ),
            "${Events._ID} = ? AND ${Events.DELETED} = 0", arrayOf("$id"), null,
        ) {
            // One moved day of a series has no rule of its own, only a link to the series.
            entry(own).let { if (getString(11).isNullOrEmpty() && getString(12).isNullOrEmpty()) it else it.copy(repeats = true, rule = null) }
                // A series has a length instead of an end.
                .let { e -> if (isNull(3)) length(getString(13))?.let { e.copy(end = e.start + it) } ?: e else e }
        }.firstOrNull()?.copy(alertMinutes = alertOf(id))
    }

    override fun add(entry: Entry): Entry? {
        val calendar = own()
        if (calendar?.shown != true) {
            Log.w("PhoneCalendar", "There is no open calendar to write to. Allowed: $allowed, there: ${calendar != null}")
            return null
        }
        val values = times(entry).apply {
            put(Events.CALENDAR_ID, calendar.id)
            put(Events.TITLE, entry.title)
            if (entry.place.isNotBlank()) put(Events.EVENT_LOCATION, entry.place)
            put(Events.AVAILABILITY, if (entry.reminder) Events.AVAILABILITY_FREE else Events.AVAILABILITY_BUSY)
        }
        val id = context.contentResolver.insert(Events.CONTENT_URI, values)?.let(ContentUris::parseId) ?: return null
        try {
            entry.alertMinutes?.let { alert(id, it) }
        } catch (_: RuntimeException) {
            // Without its alert, the entry is not what the user will be told.
            context.contentResolver.delete(uri(id), null, null)
            return null
        }
        return entry.copy(id = id)
    }

    override fun takeBack(entry: Entry) {
        remove(entry)
    }

    override fun change(before: Entry, after: Entry): Boolean {
        if (!mayWrite(before) || before.repeats) return false
        val values = times(after).apply { put(Events.TITLE, after.title) }
        if (context.contentResolver.update(uri(before.id), values, null, null) != 1) return false
        val done = after.title.startsWith(Entry.DONE) && !before.title.startsWith(Entry.DONE)
        val undone = before.title.startsWith(Entry.DONE) && !after.title.startsWith(Entry.DONE)
        if (done || undone || before.allDay != after.allDay) {
            context.contentResolver.delete(Reminders.CONTENT_URI, "${Reminders.EVENT_ID} = ?", arrayOf("${before.id}"))
            if (!done) alert(before.id, if (after.allDay) DAY_BEFORE else if (after.reminder) 0 else 30)
        }
        return true
    }

    override fun remove(before: Entry): Boolean =
        mayWrite(before) && context.contentResolver.delete(uri(before.id), null, null) == 1

    /** Only an entry of this app's calendar, and only if it is still as expected. */
    private fun mayWrite(expected: Entry): Boolean {
        val now = get(expected.id) ?: return false
        return now.removable && now.sameAs(expected)
    }

    private fun alertOf(event: Long): Int? =
        query(Reminders.CONTENT_URI, arrayOf(Reminders.MINUTES), "${Reminders.EVENT_ID} = ?", arrayOf("$event"), Reminders.MINUTES) { getInt(0) }.firstOrNull()

    private fun alert(event: Long, minutes: Int) {
        context.contentResolver.insert(Reminders.CONTENT_URI, ContentValues().apply {
            put(Reminders.EVENT_ID, event)
            put(Reminders.MINUTES, minutes)
            put(Reminders.METHOD, Reminders.METHOD_ALERT)
        })
    }

    private fun times(entry: Entry) = ContentValues().apply {
        put(Events.ALL_DAY, if (entry.allDay) 1 else 0)
        // Android wants all-day events to begin and end at midnight in UTC.
        put(Events.EVENT_TIMEZONE, if (entry.allDay) "UTC" else ZoneId.systemDefault().id)
        put(Events.DTSTART, if (entry.allDay) entry.start.toInstant(ZoneOffset.UTC).toEpochMilli() else millis(entry.start))
        if (entry.rule == null) put(Events.DTEND, if (entry.allDay) entry.end.toInstant(ZoneOffset.UTC).toEpochMilli() else millis(entry.end))
        else {
            // Android refuses a series that has an end instead of a length.
            put(Events.RRULE, entry.rule.rule(entry.allDay))
            val length = Duration.between(entry.start, entry.end)
            put(Events.DURATION, if (entry.allDay) "P${length.toDays()}D" else "P${length.seconds}S")
        }
    }

    private fun Cursor.entry(own: Long?): Entry {
        val allDay = getInt(4) == 1
        fun time(column: Int) = LocalDateTime.ofInstant(Instant.ofEpochMilli(getLong(column)), if (allDay) ZoneOffset.UTC else ZoneId.systemDefault())
        val start = time(2)
        return Entry(
            getLong(0), getString(1).orEmpty(), start, if (isNull(3)) start.plusHours(1) else time(3), allDay, getString(5).orEmpty(),
            getString(7).orEmpty(), own = getLong(6) == own, repeats = !getString(8).isNullOrEmpty() || !getString(9).isNullOrEmpty(),
            reminder = getInt(10) == Events.AVAILABILITY_FREE && !allDay,
            rule = getString(8)?.takeIf { getString(9).isNullOrEmpty() }?.let(Repeat::parse),
        )
    }

    /** Such as "P900S", "PT15M" or "P1D". */
    private fun length(text: String?): Duration? = Regex("P(?:(\\d+)W)?(?:(\\d+)D)?T?(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?").matchEntire(text.orEmpty())
        ?.groupValues?.drop(1)?.map { it.toLongOrNull() ?: 0 }?.let { (w, d, h, m, s) -> Duration.ofDays(w * 7 + d).plusHours(h).plusMinutes(m).plusSeconds(s) }

    private fun millis(time: LocalDateTime) = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** Asks Android to fetch new calendars from the user's accounts. */
    fun sync() {
        runCatching {
            android.content.ContentResolver.requestSync(null, android.provider.CalendarContract.AUTHORITY, android.os.Bundle().apply {
                putBoolean(android.content.ContentResolver.SYNC_EXTRAS_MANUAL, true)
            })
        }
    }

    private fun <T> query(uri: Uri, columns: Array<String>, where: String?, args: Array<String>?, order: String?, read: Cursor.() -> T): List<T> =
        context.contentResolver.query(uri, columns, where, args, order)?.use { c -> buildList { while (c.moveToNext()) add(c.read()) } }.orEmpty()

    companion object {
        val PERMISSIONS = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        private const val GOOGLE = "com.google"
        private const val DAY_BEFORE = 15 * 60

        /** The calendar app that the user has chosen as default, at today. */
        val APP = android.content.Intent(android.content.Intent.ACTION_VIEW)
            .setData(android.provider.CalendarContract.CONTENT_URI.buildUpon().appendPath("time").let { ContentUris.appendId(it, System.currentTimeMillis()) }.build())

        fun uri(event: Long): Uri = ContentUris.withAppendedId(Events.CONTENT_URI, event)
    }
}
