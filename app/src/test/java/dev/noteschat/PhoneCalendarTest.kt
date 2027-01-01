package dev.noteschat

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.noteschat.core.Card
import dev.noteschat.core.Change
import dev.noteschat.core.Entry
import dev.noteschat.core.EntryChange
import dev.noteschat.core.EventLink
import dev.noteschat.data.CardJson
import dev.noteschat.data.NotesDb
import dev.noteschat.data.PhoneCalendar
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneCalendarTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val phone = PhoneCalendar(app)
    private lateinit var provider: FakeCalendarProvider
    private val at = LocalDateTime.of(2026, 12, 29, 16, 0)
    private val dentist = Entry(0, "Dentist", at, at.plusHours(1), place = "Hebbal", alertMinutes = 30)

    @Before fun setUp() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Kolkata"))
        provider = Robolectric.buildContentProvider(FakeCalendarProvider::class.java).create("com.android.calendar").get()
        shadowOf(app).grantPermissions(*PhoneCalendar.PERMISSIONS.toTypedArray())
        provider.calendar(1, "My calendar", "", "LOCAL")
        provider.calendar(2, "Work", "me@example.com", "com.google")
        provider.calendar(3, "Hidden", "me@example.com", "com.google", visible = 0)
    }

    private fun own() {
        provider.calendar(4, "Notes Chat", "", "LOCAL")
        provider.calendar(5, "notes chat", "me@example.com", "com.google")
    }

    private fun minutes() = provider.db.rawQuery("SELECT minutes FROM reminders", null).use { c -> buildList { while (c.moveToNext()) add(c.getInt(0)) } }

    @Test fun `without the permission or the calendar nothing is written`() {
        assertNull(phone.own())
        assertNull(phone.add(dentist))
        provider.calendar(6, "Notes Chat", "shared@example.com", "com.google", level = 200)
        assertNull(phone.own()) // Only shared for reading.
        own()
        assertEquals("me@example.com", phone.own()!!.account)
        shadowOf(app).denyPermissions(*PhoneCalendar.PERMISSIONS.toTypedArray())
        assertNull(phone.own())
        assertNull(phone.get(1))
    }

    @Test fun `an entry comes back as it went in, with its alert`() {
        own()
        val saved = phone.add(dentist)!!
        assertEquals(dentist.copy(id = saved.id, calendar = "notes chat"), phone.get(saved.id))
        assertEquals(listOf(30), minutes())
        assertEquals(listOf(saved.id), phone.between(at.toLocalDate().atStartOfDay(), at.toLocalDate().plusDays(1).atStartOfDay()).map { it.id })
        assertTrue(phone.between(at.plusHours(1), at.plusDays(1)).isEmpty())
        val utc = provider.db.rawQuery("SELECT dtstart FROM raw", null).use { it.moveToFirst(); it.getLong(0) }
        assertEquals("2026-12-29T10:30:00Z", java.time.Instant.ofEpochMilli(utc).toString())
    }

    @Test fun `a series has a rule and a length, and is deleted as a whole`() {
        own()
        val rule = dev.noteschat.core.Repeat(dev.noteschat.core.Repeat.Unit.WEEK, 1, listOf(java.time.DayOfWeek.TUESDAY, java.time.DayOfWeek.THURSDAY))
        val pills = Entry(0, "Pills", at, at.plusMinutes(15), reminder = true, alertMinutes = 0, repeats = true, rule = rule)
        val saved = phone.add(pills)!!
        provider.db.rawQuery("SELECT rrule, duration, dtend FROM raw", null).use {
            it.moveToFirst()
            assertEquals(listOf("FREQ=WEEKLY;BYDAY=TU,TH", "P900S", null), listOf(it.getString(0), it.getString(1), it.getString(2)))
        }
        assertEquals(pills.copy(id = saved.id, calendar = "notes chat"), phone.get(saved.id))
        assertEquals(saved, dev.noteschat.data.CardJson.decode(dev.noteschat.data.CardJson.encode(listOf(dev.noteschat.core.Card.Added("a", 1, "n", "t", false, entry = saved)))).filterIsInstance<dev.noteschat.core.Card.Added>().single().entry)
        assertEquals(false, phone.change(saved, saved.copy(start = at.plusHours(1), end = at.plusHours(2))))
        // A calendar that syncs may write the same rule in another way, but another rule is another series.
        provider.db.execSQL("UPDATE raw SET rrule = 'FREQ=WEEKLY;WKST=MO;BYDAY=TH,TU', duration = 'PT15M'")
        assertTrue(phone.get(saved.id)!!.sameAs(saved))
        provider.db.execSQL("UPDATE raw SET rrule = 'FREQ=DAILY'")
        assertEquals(false, phone.remove(saved))
        provider.db.execSQL("UPDATE raw SET rrule = 'FREQ=WEEKLY;BYDAY=TU,TH'")
        assertTrue(phone.remove(saved))
        assertNull(phone.get(saved.id))
    }

    @Test fun `an all-day entry is on its day only`() {
        own()
        val day = at.toLocalDate().atStartOfDay()
        val saved = phone.add(Entry(0, "Birthday", day, day.plusDays(1), allDay = true, alertMinutes = 900))!!
        assertTrue(saved.sameAs(phone.get(saved.id)!!))
        assertEquals(1, phone.between(day, day.plusDays(1)).size)
        assertTrue(phone.between(day.plusDays(1), day.plusDays(2)).isEmpty() && phone.between(day.minusDays(1), day).isEmpty())
    }

    @Test fun `changes need the entry to be as expected, and done stops the alert`() {
        own()
        val saved = phone.add(dentist)!!
        val moved = saved.copy(start = at.plusDays(1), end = at.plusDays(1).plusHours(1))
        assertFalse(phone.change(moved, saved))
        assertTrue(phone.change(saved, moved))
        assertEquals(listOf(30), minutes())
        assertFalse(phone.remove(saved))
        assertTrue(phone.change(moved, moved.copy(title = "✓ Dentist")))
        assertTrue(minutes().isEmpty())
        assertTrue(phone.remove(moved.copy(title = "✓ Dentist")))
        assertNull(phone.get(saved.id))
    }

    @Test fun `other calendars are read if they are switched on, and never written to`() {
        own()
        val ms = at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        for ((id, title) in listOf(2 to "Review", 3 to "Secret")) {
            provider.db.execSQL("INSERT INTO raw (calendar_id, title, dtstart, dtend, allDay) VALUES (?, ?, ?, ?, 0)", arrayOf<Any>(id, title, ms, ms + 1_800_000))
        }
        provider.db.execSQL("INSERT INTO raw (calendar_id, title, dtstart, dtend, allDay, rrule) VALUES (5, 'Piano', ?, ?, 0, 'FREQ=MONTHLY;BYDAY=1TU')", arrayOf<Any>(ms, ms + 1_800_000))
        val found = phone.between(at, at.plusHours(1))
        assertEquals(setOf("Review", "Piano"), found.map { it.title }.toSet())
        val review = found.first { it.title == "Review" }
        assertEquals(false to "Work", review.own to review.calendar)
        assertTrue(found.none { phone.remove(it) || phone.change(it, it.copy(title = "x")) })
    }

    @Test fun `one moved day of a series is not touched`() {
        own()
        val saved = phone.add(dentist)!!
        provider.db.execSQL("UPDATE raw SET original_id = 99")
        assertTrue(phone.get(saved.id)!!.repeats)
        assertFalse(phone.remove(saved) || phone.change(saved, saved.copy(title = "x")))
    }

    @Test fun `an entry without its alert is not kept, and a hidden calendar is noticed`() {
        own()
        provider.db.execSQL("DROP TABLE reminders")
        assertNull(phone.add(dentist))
        provider.db.rawQuery("SELECT count(*) FROM raw", null).use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        assertTrue(phone.own()!!.shown)
        provider.db.execSQL("UPDATE calendars SET visible = 0")
        assertFalse(phone.own()!!.shown)
    }

    @Test fun `the update keeps notes, chat and old cards`() {
        // As version 0.11 left them.
        val file = java.io.File(app.cacheDir, "old.db")
        val context = object : android.content.ContextWrapper(app) { override fun getDatabasePath(name: String) = file }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, body TEXT NOT NULL, updated_at INTEGER NOT NULL)")
            db.execSQL("INSERT INTO notes VALUES (3, 'Dentist', 'Dr Rao', 5)")
            db.execSQL("CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, from_user INTEGER NOT NULL, text TEXT NOT NULL, cards TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("INSERT INTO messages VALUES (8, 1, 'hello', '[]', 5)")
            db.version = 2
        }
        val db = NotesDb(context)
        assertEquals("Dr Rao", db.get(3)!!.body)
        assertEquals(dev.noteschat.data.ChatMessage(8, true, "hello", emptyList(), 5), db.messages(9).single())
        assertTrue(db.insertMessage(true, "more", newTask = true).newTask && db.messages(9).last().newTask)
        assertTrue(db.links.all().isEmpty())
        val old = """[{"type":"added","id":"a","note":3,"title":"Dentist","text":"Dr Rao","created":true,"undone":false},""" +
            """{"note":3,"title":"Dentist","type":"rename","new":"Doctor","id":"b","status":"PENDING"}]"""
        assertEquals(listOf(Card.Added("a", 3, "Dentist", "Dr Rao", true), Card.Proposal("b", Change.RenameNote(3, "Dentist", "Doctor"))), CardJson.decode(old))
    }

    @Test fun `cards and links survive a restart`() {
        val entry = dentist.copy(id = 7)
        val cards = listOf(
            Card.Added("a", 1, "Dentist", "line", false, entry = entry),
            Card.Added("b", 1, "Shopping", "milk", false),
            Card.Proposal("c", Change.EventOnly(7, "Dentist"), calendar = listOf(EntryChange(entry, null), EntryChange(entry, entry.copy(allDay = true))), reason = "Moved"),
        )
        assertEquals(cards, CardJson.decode(CardJson.encode(cards)))
        val link = EventLink(7, 1, "line", "Dentist", at)
        NotesDb(app).links.put(link)
        assertEquals(listOf(link), NotesDb(app).links.all())
        NotesDb(app).links.remove(7)
        assertTrue(NotesDb(app).links.all().isEmpty())
    }
}
