package dev.noteschat.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgendaTest {
    /** A Friday. */
    private val now = LocalDateTime.of(2026, 12, 25, 13, 0)
    private val today = now.toLocalDate()
    private val notes = FakeNotes()
    private val agenda = FakeAgenda()
    private val links = FakeLinks()
    private val cards = mutableListOf<Card>()
    private var id = 0

    private fun tools(message: String, kind: Kind = Kind.SEVERAL, recording: String? = null) =
        NoteTools(notes, message, today, emptyList(), { "c${id++}" }, recording, kind, agenda = agenda, links = links, now = now) { cards += it }

    private fun save(message: String, vararg args: Pair<String, Any?>) = tools(message, Kind.SAVE).run("save_event", mapOf(*args))
    private fun dentist() = save("Dentist Tuesday at 4", "text" to "Dentist Tuesday at 4", "title" to "Dentist", "date" to "2026-12-29", "time" to "16:00", "note" to "Dentist")
    private fun applier() = ChangeApplier(notes, agenda, links)
    private val dentistLine = "Dentist Tuesday at 4 (Tue 29 Dec 2026, 4:00 pm, calendar entry created)"

    @Test fun `an event goes in a note and the calendar, and undo takes both back`() {
        notes.seed("Dentist", "Dr Rao")
        dentist()
        assertEquals("Dr Rao\n$dentistLine", notes.get(1)!!.body)
        val entry = agenda.map.values.single()
        assertEquals(LocalDateTime.of(2026, 12, 29, 16, 0) to LocalDateTime.of(2026, 12, 29, 17, 0), entry.start to entry.end)
        assertEquals(30, entry.alertMinutes)
        val card = cards.single() as Card.Added
        assertEquals(entry, card.entry)
        assertTrue(applier().undo(card))
        assertEquals("Dr Rao", notes.get(1)!!.body)
        assertTrue(agenda.map.isEmpty() && links.map.isEmpty())
    }

    @Test fun `a reminder alerts at its time, at nine if there is none, and goes in Reminders`() {
        save("remind me tomorrow at 11 to call the bank", "text" to "Call the bank", "title" to "Call the bank", "date" to "2026-12-26", "time" to "11:00", "remind" to true)
        save("remind me on Monday to pay the fees", "text" to "Pay the fees", "title" to "Pay fees", "date" to "2026-12-28", "remind" to "true")
        val (bank, fees) = agenda.map.values.toList()
        assertEquals(0, bank.alertMinutes)
        assertTrue(bank.reminder)
        assertEquals(LocalTime.of(9, 0), fees.start.toLocalTime())
        assertEquals("Call the bank (Sat 26 Dec 2026, 11:00 am, calendar entry created)\nPay the fees (Mon 28 Dec 2026, 9:00 am, calendar entry created)", notes.all().single { it.title == "Reminders" }.body)
    }

    @Test fun `a day without a time is an all-day entry`() {
        save("Ravi's birthday is on 5 January", "text" to "Ravi's birthday", "title" to "Ravi's birthday", "date" to "2027-01-05")
        val entry = agenda.map.values.single()
        assertTrue(entry.allDay)
        assertEquals(LocalDate.of(2027, 1, 6).atStartOfDay(), entry.end)
        assertTrue("(Tue 5 Jan 2027, calendar entry created)" in notes.all().single().body)
    }

    @Test fun `if the calendar fails the text is still saved, and the note does not claim an entry`() = runBlocking {
        agenda.broken = true
        val call = ModelReply("", listOf(ToolRequest("save_event", mapOf("text" to "Dentist tomorrow at 4", "title" to "Dentist", "date" to "2026-12-26", "time" to "16:00"))))
        val answer = Agent(ScriptedModel(call, ModelReply("Saved.", emptyList())), WithInstructions(notes, object : InstructionStore { override var text = "" }), agenda = agenda, links = links) { "save" }
            .run("Dentist tomorrow at 4", now, emptyList(), emptyList(), { "c" }, onCard = { cards += it }, onText = {})
        assertEquals("Dentist tomorrow (Sat 26 Dec) at 4", notes.all().single().body)
        assertTrue(answer, Agent.NO_ENTRY in answer)
        assertTrue(links.map.isEmpty())
    }

    @Test fun `if the note can't be saved there is no entry either`() {
        val failing = object : AppendOnlyNotes by notes { override fun create(title: String, body: String): Note = throw java.io.IOException("full") }
        val tools = NoteTools(failing, "Dentist Tuesday at 4", today, emptyList(), { "c" }, agenda = agenda, links = links, now = now) { cards += it }
        runCatching { tools.run("save_event", mapOf("text" to "Dentist", "title" to "Dentist", "date" to "2026-12-29", "time" to "16:00")) }
        assertTrue(agenda.map.isEmpty() && cards.isEmpty())
    }

    @Test fun `wrong dates are sent back to the model`() {
        for ((message, date) in listOf(
            "Dentist Tuesday at 4" to "2026-12-30", "kal 5 baje meeting" to "2026-12-27", "parso doctor" to "2026-12-26", "party on 3 January" to "2027-01-04",
            "Dec 31 dinner" to "2027-12-30", "mangalwar ko dentist" to "2026-12-28", "Tuesday 29 December" to "2026-12-28",
        )) {
            val result = save(message, "text" to "x", "title" to "x", "date" to date, "time" to "17:00")
            assertTrue("$message $result", "the user said" in "${result["error"]}")
        }
        assertTrue(agenda.map.isEmpty() && notes.all().isEmpty())
        for ((message, date) in listOf(
            "Dentist Tuesday at 4" to "2026-12-29", "next Tuesday" to "2027-01-05", "kal 5 baje" to "2026-12-26", "parson" to "2026-12-27", "Tuesday 29 December" to "2026-12-29",
            "from 5 Jan to 8 Jan" to "2027-01-05", "tomorrow prepare for Tuesday's demo" to "2026-12-26", "Tuesday 30 December" to "2026-12-30", "may 5 people come" to "2026-12-26",
        )) if (message != "may 5 people come") assertNull(message, DateCheck.problem(LocalDate.parse(date), message, today))
    }

    @Test fun `four means the afternoon unless the user says otherwise`() {
        assertEquals(LocalTime.of(16, 0), DateCheck.daytime(LocalTime.of(4, 0), "at 4"))
        assertEquals(LocalTime.of(4, 0), DateCheck.daytime(LocalTime.of(4, 0), "flight at 4 am"))
        assertEquals(LocalTime.of(4, 30), DateCheck.daytime(LocalTime.of(4, 30), "subah 4:30 ki flight"))
        assertEquals(LocalTime.of(9, 0), DateCheck.parseTime("9:00"))
        assertEquals(LocalTime.of(14, 5), DateCheck.parseTime("14:05:00"))
    }

    @Test fun `the past and repeating events stay in the notes`() {
        assertTrue("has passed" in "${save("lunch was at 12 today", "text" to "Lunch", "title" to "Lunch", "date" to "2026-12-25", "time" to "12:00")["error"]}")
        assertTrue("Repeating" in "${save("piano every Saturday at 11", "text" to "Piano", "title" to "Piano", "date" to "2026-12-26", "time" to "11:00")["error"]}")
        assertTrue(agenda.map.isEmpty())
    }

    @Test fun `the same event is not added twice`() {
        dentist()
        cards.clear()
        dentist()
        assertEquals(1, agenda.map.size)
        assertEquals(dentistLine, (cards.single() as Card.Duplicate).text)
    }

    @Test fun `a reminder with only a time is asked about, and an event is not a reminder`() {
        assertTrue("save_event" in "${tools("remind me at 6 to call Ravi", Kind.SAVE).run("create_note", mapOf("title" to "Ravi", "text" to "call Ravi"))["error"]}")
        assertEquals("saved", tools("the shop opens at 10 am", Kind.SAVE).run("create_note", mapOf("title" to "Shop", "text" to "the shop opens at 10 am"))["status"])
        save("remind me at 6 to call Ravi", "text" to "call Ravi", "title" to "Call Ravi", "date" to "2026-12-25", "time" to "06:00", "remind" to true)
        assertEquals(LocalDateTime.of(2026, 12, 25, 18, 0), agenda.map.values.single().start)
        agenda.map.clear()
        save("movie tomorrow at 7 pm", "text" to "movie", "title" to "Movie", "date" to "2026-12-26", "time" to "19:00", "remind" to true)
        assertEquals(30, agenda.map.values.single().alertMinutes)
        for (text in listOf("6 baje", "5:30", "at 6", "9 am", "by 7")) assertTrue(text, DateCheck.namesTime(text))
        for (text in listOf("33 psi", "at 1.5 percent", "room 6")) assertFalse(text, DateCheck.namesTime(text))
    }

    @Test fun `a note with a day is asked about once`() {
        val tools = tools("Tax papers are due on Monday", Kind.SAVE)
        val call = mapOf("title" to "Tax", "text" to "Tax papers are due on Monday")
        assertTrue("save_event" in "${tools.run("create_note", call)["error"]}")
        assertEquals("saved", tools.run("create_note", call)["status"])
        assertEquals("saved", tools("milk", Kind.SAVE).run("create_note", mapOf("title" to "Shopping", "text" to "milk"))["status"])
    }

    private fun proposal() = cards.filterIsInstance<Card.Proposal>().last()

    @Test fun `moving waits for the user and then changes both`() {
        dentist()
        val event = agenda.map.keys.single()
        val move = tools("move the dentist to 5:30")
        assertTrue("with text" in "${move.run("change_event", mapOf("event_id" to event, "time" to "17:30"))["error"]}")
        move.run("change_event", mapOf("event_id" to event, "time" to "17:30", "text" to "Dentist Tuesday at 5:30"))
        assertEquals(dentistLine, notes.all().single().body)
        assertEquals(16, agenda.map.values.single().start.hour)
        assertTrue(applier().apply(proposal()))
        assertEquals("Dentist Tuesday at 5:30 (Tue 29 Dec 2026, 5:30 pm, calendar entry created)", notes.all().single().body)
        assertEquals(LocalDateTime.of(2026, 12, 29, 18, 30), agenda.map.values.single().end)
        // The link has followed, so it can be cancelled.
        tools("cancel it").run("cancel_event", mapOf("event_id" to event))
        assertTrue(applier().apply(proposal()))
        assertEquals("", notes.all().single().body)
        assertTrue(agenda.map.isEmpty() && links.map.isEmpty())
    }

    @Test fun `done puts a tick in both places`() {
        dentist()
        tools("dentist is done").run("change_event", mapOf("event_id" to agenda.map.keys.single(), "done" to true))
        assertTrue(applier().apply(proposal()))
        assertEquals("✓ Dentist", agenda.map.values.single().title)
        assertTrue(notes.all().single().body.startsWith("✓ Dentist Tuesday at 4 (Tue"))
    }

    @Test fun `neither changes if one of them is not as shown`() {
        dentist()
        val entry = agenda.map.values.single()
        tools("cancel the dentist").run("cancel_event", mapOf("event_id" to entry.id))
        val cancel = proposal()
        agenda.map[entry.id] = entry.copy(start = entry.start.plusHours(1), end = entry.end.plusHours(1))
        assertFalse(applier().apply(cancel))
        assertEquals(dentistLine, notes.all().single().body)
        agenda.map[entry.id] = entry
        notes.map[1] = notes.map[1]!!.copy(body = "Rewritten")
        assertFalse(applier().apply(cancel))
        assertEquals(listOf("Dentist"), agenda.map.values.map { it.title })
    }

    @Test fun `deleting the line or the note also cancels the coming entry`() {
        dentist()
        tools("delete that line").run("delete_lines", mapOf("note_id" to 1, "lines" to listOf(1)))
        assertEquals(listOf("Dentist"), proposal().calendar.map { it.before.title })
        assertNull(proposal().calendar.single().after)
        tools("delete the note").run("delete_note", mapOf("note_id" to 1))
        assertTrue(applier().apply(proposal()))
        assertTrue(agenda.map.isEmpty() && notes.all().isEmpty())
    }

    @Test fun `a line with an entry is not changed behind its back`() {
        dentist()
        val result = tools("dentist at 5").run("replace_line", mapOf("note_id" to 1, "line" to 1, "new_text" to "Dentist at 5"))
        assertTrue("change_event" in "${result["error"]}")
    }

    @Test fun `other calendars and repeating events are only read`() {
        val work = agenda.seed("Review", "2026-12-28T10:00", own = false, calendar = "Work")
        val piano = agenda.seed("Piano", "2026-12-26T11:00", repeats = true)
        for (e in listOf(work, piano)) {
            assertNotNull(tools("cancel").run("cancel_event", mapOf("event_id" to e.id))["error"])
            assertNotNull(tools("move").run("change_event", mapOf("event_id" to e.id, "time" to "12:00"))["error"])
        }
        assertTrue(cards.isEmpty())
        val found = "${tools("next week?", Kind.QUESTION).run("find_events", mapOf("from" to "2026-12-26", "to" to "2026-12-31"))["result"]}"
        assertEquals("[event 12] Sat 2026-12-26 11:00-12:00 Piano (repeats)\n[event 11] Mon 2026-12-28 10:00-11:00 Review (read only, in calendar Work)", found)
    }

    @Test fun `a question can't change the calendar`() {
        dentist()
        for (name in listOf("save_event", "change_event", "cancel_event")) {
            assertTrue("Not allowed" in "${tools("when is it?", Kind.QUESTION).run(name, mapOf("event_id" to 11))["error"]}")
        }
    }

    @Test fun `an entry changed in the calendar app is suggested for the note, once`() {
        dentist()
        val entry = agenda.map.values.single()
        fun drift() = Drift.find(agenda, links, notes, now, emptyList())
        assertTrue(drift().isEmpty())
        agenda.map[entry.id] = entry.copy(start = entry.start.plusDays(1), end = entry.end.plusDays(1))
        val (moved, reason) = drift().single()
        assertEquals("Dentist Tuesday at 4 (Wed 30 Dec 2026, 4:00 pm, calendar entry created)", moved.new)
        assertTrue(applier().apply(Card.Proposal("d", moved, reason = reason)))
        assertTrue(drift().isEmpty())
        agenda.map.clear()
        val (gone, _) = drift().single()
        assertEquals("Dentist Tuesday at 4 (Wed 30 Dec 2026, 4:00 pm, no longer in the calendar)", gone.new)
        assertTrue(applier().apply(Card.Proposal("d", gone)))
        assertTrue(drift().isEmpty() && links.map.isEmpty())
    }

    @Test fun `an entry with a new number is found again, and a rewritten line goes its own way`() {
        dentist()
        val entry = agenda.map.values.single()
        agenda.map.clear()
        agenda.map[99] = entry.copy(id = 99)
        assertTrue(Drift.find(agenda, links, notes, now, emptyList()).isEmpty())
        assertEquals(setOf(99L), links.map.keys)
        notes.map[1] = notes.map[1]!!.copy(body = "Dentist, ask about fees")
        assertTrue(Drift.find(agenda, links, notes, now, emptyList()).isEmpty())
        assertTrue(links.map.isEmpty())
        assertEquals(1, agenda.map.size)
    }

    @Test fun `the model gets the dates and the calendar with its second step, if there is one`() {
        agenda.seed("Dentist", "2026-12-29T16:00")
        fun prompt(kind: String, with: EditableAgenda?) = runBlocking {
            val model = ScriptedModel(ModelReply("Okay.", emptyList()))
            Agent(model, notes, agenda = with, links = links) { kind }.run("what's on?", now, emptyList(), emptyList(), { "c" }, onCard = {}, onText = {})
            model.prompts.first()
        }
        assertTrue("[event 11] Tue 2026-12-29 16:00-17:00 Dentist" in prompt("question", agenda))
        assertTrue("today is Fri 2026-12-25. Sat 2026-12-26" in prompt("save", agenda))
        assertFalse("[event" in prompt("save", agenda))
        assertFalse("2026-12" in prompt("question", null))
        assertFalse("save_event" in Prompt.system(""))
        assertTrue("save_event" in Prompt.system("", withCalendar = true))
    }
}
