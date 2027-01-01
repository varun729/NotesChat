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

    @Test fun `while the calendar is not open, the entry waits, and is made later without the model`() = runBlocking {
        agenda.open = false
        val call = ModelReply("", listOf(ToolRequest("save_event", mapOf("text" to "Dentist tomorrow at 4", "title" to "Dentist", "date" to "2026-12-26", "time" to "16:00"))))
        val answer = Agent(ScriptedModel(call, ModelReply("Saved in your calendar.", emptyList())), WithInstructions(notes, object : InstructionStore { override var text = "" }), agenda = agenda, links = links) { "save" }
            .run("Dentist tomorrow at 4", now, emptyList(), emptyList(), { "c" }, onCard = { cards += it }, onText = {})
        assertEquals(Agent.NOT_OPEN, answer)
        val card = cards.filterIsInstance<Card.Unscheduled>().single()
        assertEquals("Dentist" to LocalDateTime.of(2026, 12, 26, 16, 0), card.entry.title to card.entry.start)
        assertEquals(card.line, notes.all().single().body)
        assertTrue(agenda.map.isEmpty())
        val applier = ChangeApplier(WithInstructions(notes, object : InstructionStore { override var text = "" }), agenda, links)
        assertEquals(null, applier.schedule(card, now)) // Still not open.
        agenda.open = true
        val done = applier.schedule(card, now)!!
        assertEquals("Dentist tomorrow at 4 (Sat 26 Dec 2026, 4:00 pm, calendar entry created)", notes.all().single().body)
        assertEquals(done.line, notes.all().single().body)
        assertEquals(30, agenda.map.values.single().alertMinutes)
        assertEquals(done.entry.id, links.map.keys.single())
        // A second time, for example after it was added in the calendar app, makes no second entry.
        applier.schedule(card, now)
        assertEquals(1, agenda.map.size)
    }

    @Test fun `asking for the waiting entries is told from new messages`() {
        fun card(id: String, title: String) = Card.Unscheduled(id, Entry(0, title, now.plusDays(1), now.plusDays(1).plusHours(1)), 1, "Reminders", title, title)
        val waiting = listOf(card("1", "Dentist"), card("2", "Call the bank"))
        fun asked(text: String) = Waiting.asked(text, waiting)?.map { it.id }
        for (text in listOf("Add it to my calendar now", "create the calendar entry that failed earlier", "calendar entry bana do", "ab calendar mein daal do", "Please create the reminder now")) assertEquals(text, listOf("2"), asked(text))
        for (text in listOf("add them all to the calendar", "create the calendar entries", "I have opened the calendar", "calendar khol diya")) assertEquals(text, listOf("1", "2"), asked(text))
        assertEquals(listOf("1"), asked("add the dentist to my calendar"))
        for (text in listOf("add milk to the shopping list", "remind me tomorrow at 5 to call mummy", "add haircut to my calendar", "add dentist to the calendar on Friday", "what is in my calendar?", "add a reminder at 6 pm")) assertEquals(text, null, asked(text))
        assertEquals(null, Waiting.asked("add it to my calendar", emptyList()))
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
            "from 5 Jan to 8 Jan" to "2027-01-05", "tomorrow prepare for Tuesday's demo" to "2026-12-26", "Tuesday 30 December" to "2026-12-30", "exam on Friday, remind me a day before" to "2026-12-31",
            "Dentist on Tuesday and exam on 5 January" to "2026-12-29", "call Mark 5 pm" to "2026-12-25", "meeting in Marathahalli 5 pm" to "2026-12-25",
            "5 बजे निकलना है" to "2026-12-25", "maybe 10 people come today" to "2026-12-25", "dinner in Mar 5 pm" to "2026-12-25",
        )) assertNull(message, DateCheck.problem(LocalDate.parse(date), message, today))
    }

    @Test fun `four means the afternoon unless the user says otherwise`() {
        assertEquals(LocalTime.of(16, 0), DateCheck.daytime(LocalTime.of(4, 0), "at 4"))
        assertEquals(LocalTime.of(4, 0), DateCheck.daytime(LocalTime.of(4, 0), "flight at 4 am"))
        assertEquals(LocalTime.of(4, 30), DateCheck.daytime(LocalTime.of(4, 30), "subah 4:30 ki flight"))
        assertEquals(LocalTime.of(9, 0), DateCheck.parseTime("9:00"))
        assertEquals(LocalTime.of(14, 5), DateCheck.parseTime("14:05:00"))
    }

    @Test fun `the past stays in the notes, and a repeating event repeats`() {
        save("lunch was at 12 today", "text" to "Lunch", "title" to "Lunch", "date" to "2026-12-25", "time" to "12:00")
        save("piano every Saturday at 11", "text" to "Piano", "title" to "Piano", "date" to "2026-12-26", "time" to "11:00")
        assertEquals("every Saturday, 11:00 am, from Sat 26 Dec 2026", agenda.map.values.single().whenText)
        assertEquals(listOf(false, true), cards.filterIsInstance<Card.Added>().map { it.entry != null })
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

    @Test fun `the day of a move is checked, unless it is the old day`() {
        dentist()
        val event = agenda.map.keys.single()
        fun move(message: String, date: String?) =
            tools(message).run("change_event", mapOf("event_id" to event, "date" to date, "time" to "11:00", "text" to "Dentist"))["error"]
        assertNotNull(move("dentist ab Thursday ko 11 baje hai", null))
        assertNotNull(move("dentist ab Thursday ko 11 baje hai", "2026-12-30"))
        assertNull(move("dentist ab Thursday ko 11 baje hai", "2026-12-31"))
        assertNull(move("move the Tuesday dentist to the 30th", "2026-12-30"))
        assertNull(move("postpone the dentist by two days", "2026-12-31"))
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

    // Found in the review

    private fun turn(message: String, model: ChatModel): String = runBlocking {
        Agent(model, WithInstructions(notes, object : InstructionStore { override var text = "" }), agenda = agenda, links = links) { "save" }
            .run(message, now, emptyList(), emptyList(), { "c${id++}" }, onCard = { cards += it }, onText = {})
    }

    private class Broken(private val first: ModelReply?) : ChatModel {
        override suspend fun sendUser(text: String, onText: (String) -> Unit) = first ?: error("no memory")
        override suspend fun sendToolResults(results: List<ToolResult>, onText: (String) -> Unit): ModelReply = error("no memory")
    }

    @Test fun `a message is not lost when the model fails or gives up`() {
        val message = "remind me at 6 to call Ravi"
        val asNote = ModelReply("", listOf(ToolRequest("create_note", mapOf("title" to "Ravi", "text" to "call Ravi"))))
        for (model in listOf(Broken(null), Broken(asNote), ScriptedModel(asNote, ModelReply("Sorry.", emptyList())))) {
            notes.map.clear()
            val answer = turn(message, model)
            // The message leaves no doubt, so the app makes the entry itself.
            assertEquals("at 6 to call Ravi (Fri 25 Dec 2026, 6:00 pm, calendar entry created)", notes.all().single().body)
            assertEquals(LocalDateTime.of(2026, 12, 25, 18, 0), agenda.map.values.single().start)
            agenda.map.clear()
            assertEquals(model is Broken, Agent.STOPPED in answer)
        }
        // Here it does not know the day.
        val unclear = "remind me to call Ravi before Tuesday or Friday"
        notes.map.clear()
        val answer = turn(unclear, Broken(null))
        assertEquals(unclear, notes.all().single().body)
        assertTrue(answer, Agent.NOT_SCHEDULED in answer && "no memory" in answer)
        assertTrue(agenda.map.isEmpty())
    }

    @Test fun `the message from the phone works without any help from the model`() {
        val message = "remind me to start reviewing papers for ISCA on 28 December at 5 pm"
        turn(message, Broken(null))
        val entry = agenda.map.values.single()
        assertEquals(LocalDateTime.of(2026, 12, 28, 17, 0), entry.start)
        assertEquals(0, entry.alertMinutes)
        assertEquals("start reviewing papers for ISCA on 28 December at 5 pm (Mon 28 Dec 2026, 5:00 pm, calendar entry created)", notes.all().single().body)
        assertEquals(entry, (cards.single() as Card.Added).entry)
    }

    @Test fun `a repeated call keeps the details of the refused one`() {
        val tools = tools("remind me on 28 December at 5 pm to review", Kind.SAVE)
        assertNotNull(tools.run("save_event", mapOf("text" to "review", "title" to "Review", "date" to "2026-12-29", "remind" to true, "note" to "Work"))["error"])
        assertNull(tools.run("save_event", mapOf("text" to "review", "title" to "Review", "date" to "2026-12-28"))["error"])
        val entry = agenda.map.values.single()
        assertEquals(LocalDateTime.of(2026, 12, 28, 17, 0) to true, entry.start to entry.reminder)
        assertEquals("Work", notes.all().single().title)
    }

    @Test fun `only one clear day and time is read without the model`() {
        for ((message, day) in listOf("on 28 December" to "2026-12-28", "kal" to "2026-12-26", "Tuesday 29 December" to "2026-12-29", "on Friday" to "2027-01-01",
            "Tuesday or Friday" to null, "two days before Friday" to null, "5 January 2028" to null, "no day" to null)) assertEquals(message, day, DateCheck.day(message, today)?.toString())
        for ((message, time) in listOf("at 5 pm" to "17:00", "at 5" to "05:00", "shaam 7 baje" to "19:00", "subah 8 baje" to "08:00", "at 5.30 pm" to "17:30", "14:30" to "14:30",
            "5 pm to 7 pm" to null, "at the bank" to null)) assertEquals(message, time, DateCheck.clockTime(message))
    }

    @Test fun `a long message keeps all its text below the event`() {
        val message = "School trip on Tuesday at 9.\n" + (1..9).joinToString("\n") { "Bring item $it" }
        save(message, "text" to "\$MESSAGE", "title" to "School trip", "date" to "2026-12-29", "time" to "09:00")
        val body = notes.all().single().body
        assertEquals("School trip (Tue 29 Dec 2026, 9:00 am, calendar entry created)\n$message", body)
        assertTrue(applier().undo(cards.single() as Card.Added))
        assertTrue(notes.all().isEmpty() && agenda.map.isEmpty())
        save("Dentist Tuesday at 4", "text" to "\$MESSAGE", "title" to "Dentist", "date" to "2026-12-29", "time" to "16:00")
        assertEquals(dentistLine, notes.all().single().body)
    }

    @Test fun `a failure halfway leaves the very same entry and note`() {
        notes.seed("Dentist", "Dr Rao")
        dentist()
        val entry = agenda.map.values.single()
        tools("cancel").run("cancel_event", mapOf("event_id" to entry.id))
        val cancel = proposal()
        // The note changed: the calendar must not even be touched, because a restored entry would be a new one.
        val body = notes.map[1]!!
        notes.map[1] = body.copy(body = "Dr Rao\n$dentistLine, bring X-rays")
        assertFalse(applier().apply(cancel))
        assertEquals(entry, agenda.map[entry.id])
        notes.map[1] = body
        // The calendar app fails, by answer or by exception: the note goes back.
        for (broken in listOf(object : EditableAgenda by agenda { override fun remove(before: Entry) = false },
            object : EditableAgenda by agenda { override fun remove(before: Entry): Boolean = throw SecurityException() })) {
            val applier = ChangeApplier(notes, broken, links)
            assertFalse(applier.apply(cancel))
            assertFalse(applier.undo(cards.first() as Card.Added))
            assertEquals("Dr Rao\n$dentistLine", notes.all().single().body)
        }
        assertTrue(applier().apply(cancel))
    }

    @Test fun `a doubted date is accepted when the model insists`() {
        val tools = tools("movie on Tuesday", Kind.SAVE)
        val call = mapOf("text" to "movie", "title" to "Movie", "date" to "2026-12-30", "time" to "19:00")
        assertNotNull(tools.run("save_event", call)["error"])
        assertNull(tools.run("save_event", call)["error"])
    }

    @Test fun `only real repeating words count`() {
        for (text in listOf("piano every Saturday", "har somwar ko gym", "take it daily", "हर दिन दवा", "every other day", "yoga on Sundays", "roz subah", "gym every Mon and Wed at 7", "call every two weeks", "every few days", "every 1st of the month pay rent", "every working day", "har do hafte", "pay rent monthly on the 5th", "everyday at 6", "roj subah"))
            assertTrue(text, DateCheck.repeats(text))
        for (text in listOf("कल दोपहर 2 बजे डॉक्टर", "शहर जाना है", "send the monthly report on Friday", "a gift for each kid tomorrow", "call every guest tomorrow", "weekly sync Monday at 10"))
            assertFalse(text, DateCheck.repeats(text))
    }

    @Test fun `moving and cancelling an entry without a line are two cards`() {
        val lunch = agenda.seed("Lunch", "2026-12-28T13:00")
        val tools = NoteTools(notes, "x", today, listOf(Change.EventOnly(lunch.id, "Lunch")), { "c${id++}" }, agenda = agenda, links = links, now = now) { cards += it }
        repeat(2) { tools.run("change_event", mapOf("event_id" to lunch.id, "time" to "14:00")) }
        tools.run("cancel_event", mapOf("event_id" to lunch.id))
        assertEquals(2, cards.size)
    }

    @Test fun `a line with an entry is never offered for replacing`() {
        dentist()
        cards.clear()
        tools("Dentist Tuesday at 4, ask fees").run("append_to_note", mapOf("note_id" to 1, "text" to "Dentist Tuesday at 4 (Tue 29 Dec 2026)"))
        tools("x").run("append_to_note", mapOf("note_id" to 1, "text" to "Dentist Tuesday at 4 (Tue 29 Dec 2026)"))
        assertTrue(cards.none { it is Card.Similar && EventLine.hasEntry(it.old.text) })
    }

    @Test fun `something new about a known event goes in the note, without a second entry`() {
        dentist()
        save("Dentist Tuesday at 4, carry the X-rays", "text" to "Dentist Tuesday at 4, carry the X-rays", "title" to "Dentist", "date" to "2026-12-29", "time" to "16:00")
        assertEquals(1, agenda.map.size)
        assertTrue("carry the X-rays" in notes.all().single().body)
        assertTrue(applier().undo(cards.last() as Card.Added))
        assertEquals(1, agenda.map.size)
        assertEquals(dentistLine, notes.all().single().body)
    }

    @Test fun `end times`() {
        fun end(from: String, to: String): LocalDateTime {
            agenda.map.clear()
            save("party tomorrow", "text" to "Party", "title" to "Party", "date" to "2026-12-26", "time" to from, "end_time" to to)
            return agenda.map.values.single().end
        }
        assertEquals(LocalDateTime.of(2026, 12, 27, 2, 0), end("22:00", "02:00"))
        assertEquals(LocalDateTime.of(2026, 12, 26, 18, 0), end("09:00", "06:00"))
        assertEquals(LocalDateTime.of(2026, 12, 26, 11, 0), end("10:00", "11:00"))
        assertEquals(LocalDateTime.of(2026, 12, 26, 18, 30), end("17:00", "18:30"))
        assertEquals(LocalTime.of(19, 0), DateCheck.parseTime("7:00 PM"))
        assertEquals(LocalTime.of(0, 15), DateCheck.parseTime("12:15 am"))
        assertNull(DateCheck.parseTime("25:00"))
    }

    @Test fun `an alert that would be too late is not promised`() {
        save("sports day tomorrow", "text" to "Sports day", "title" to "Sports day", "date" to "2026-12-26")
        save("fair on Sunday", "text" to "Fair", "title" to "Fair", "date" to "2026-12-27")
        save("holiday today", "text" to "Holiday", "title" to "Holiday", "date" to "2026-12-25")
        assertEquals(listOf(360, 900, null), agenda.map.values.map { it.alertMinutes })
    }

    @Test fun `a cut calendar says so`() {
        repeat(12) { agenda.seed("Meeting $it", "2026-12-28T0${8 + it / 6}:${10 + it % 6}") }
        agenda.seed("Lunch", "2027-01-01T13:00")
        val model = ScriptedModel(ModelReply("Okay.", emptyList()))
        runBlocking { Agent(model, notes, agenda = agenda, links = links) { "question" }.run("free on 1 January?", now, emptyList(), emptyList(), { "c" }, onCard = {}, onText = {}) }
        assertTrue(model.prompts.first(), "only until Mon 2026-12-28. There is more" in model.prompts.first())
    }

    @Test fun `flying to another time zone changes nothing`() {
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Kolkata"))
            val at = LocalDateTime.of(2026, 12, 29, 16, 0)
            val stored = Entry.store(at, day = false)
            val day = Entry.store(at.toLocalDate().atStartOfDay(), day = true)
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Tokyo"))
            assertEquals(at.plusMinutes(210), Entry.restore(stored))
            assertEquals(at.toLocalDate().atStartOfDay(), Entry.restore(day))
            // Entry and link have moved together, only the line still has the old time.
            dentist()
            val e = agenda.map.values.single().let { it.copy(start = it.start.plusMinutes(210), end = it.end.plusMinutes(210)) }
            agenda.map[e.id] = e
            links.map[e.id] = links.map[e.id]!!.copy(start = e.start)
            assertTrue(Drift.find(agenda, links, notes, now, emptyList()).isEmpty())
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }

    @Test fun `a calendar that can't be read does not stop saving`() {
        val failing = object : EditableAgenda by agenda {
            override fun between(from: LocalDateTime, to: LocalDateTime): List<Entry> = throw SecurityException()
            override fun add(entry: Entry): Entry? = throw SecurityException()
        }
        val tools = NoteTools(notes, "Dentist Tuesday at 4", today, emptyList(), { "c" }, agenda = failing, links = links, now = now) { cards += it }
        tools.run("save_event", mapOf("text" to "Dentist Tuesday at 4", "title" to "Dentist", "date" to "2026-12-29", "time" to "16:00"))
        assertTrue("Dentist Tuesday at 4" in notes.all().single().body && tools.calendarFailed)
    }

    // Found in the second review

    private class Steps(private vararg val replies: () -> ModelReply) : ChatModel {
        private var next = 0
        override suspend fun sendUser(text: String, onText: (String) -> Unit) = replies.getOrNull(next++)?.invoke() ?: error("no memory")
        override suspend fun sendToolResults(results: List<ToolResult>, onText: (String) -> Unit) = replies.getOrNull(next++)?.invoke() ?: error("no memory")
    }

    private fun call(name: String, vararg args: Pair<String, Any?>) = { ModelReply("", listOf(ToolRequest(name, mapOf(*args)))) }

    @Test fun `a failure after reading saves the message exactly once`() {
        for (model in listOf(
            Steps(call("search_notes", "query" to "wifi")),
            Steps(call("search_notes", "query" to "wifi"), { ModelReply("", emptyList()) }),
            Steps(call("search_notes", "query" to "wifi"), { error("no memory") }, call("create_note", "title" to "Wifi", "text" to "Wifi password: 1234")),
        )) {
            notes.map.clear()
            turn("wifi password is 1234", model)
            assertEquals(listOf("wifi password is 1234"), notes.all().map { it.body })
        }
    }

    @Test fun `only text that was to be saved is saved after a refusal`() {
        val answer = turn("forget the milk", Steps(call("delete_lines", "note_id" to 1, "lines" to listOf(1)), { ModelReply("There is no milk in your notes.", emptyList()) }))
        assertTrue(notes.all().isEmpty())
        assertTrue(answer, "no milk" in answer && Agent.NOTHING_DONE in answer)
    }

    @Test fun `the user is told if one of two things was not saved`() {
        val wrong = call("save_event", "text" to "Dentist Tuesday at 4", "title" to "Dentist", "date" to "2026-12-30", "time" to "16:00")
        val answer = turn("buy milk. Dentist Tuesday at 4", Steps(call("create_note", "title" to "Shopping", "text" to "milk"), wrong, { ModelReply("Saved.", emptyList()) }))
        assertTrue(answer, "This part was not saved: Dentist Tuesday at 4" in answer)
        val right = call("save_event", "text" to "Dentist Tuesday at 4", "title" to "Dentist", "date" to "2026-12-29", "time" to "16:00")
        assertEquals("Saved.", turn("Dentist Tuesday at 4", Steps(wrong, right, { ModelReply("Saved.", emptyList()) })))
    }

    @Test fun `a tool call that came out as text is not shown`() {
        val right = call("save_event", "text" to "Dentist Tuesday at 4", "title" to "Dentist", "date" to "2026-12-29", "time" to "16:00")
        assertEquals("Saved.", turn("Dentist Tuesday at 4", Steps(right, { ModelReply("call:append_to_note{note_id:6,text:\"Dentist\"}", emptyList()) })))
    }

    @Test fun `through the night`() {
        fun end(message: String, from: String, to: String): LocalDateTime {
            agenda.map.clear()
            save(message, "text" to "x", "title" to "Shift", "date" to "2026-12-26", "time" to from, "end_time" to to)
            return agenda.map.values.single().end
        }
        assertEquals(LocalDateTime.of(2026, 12, 27, 5, 30), end("train 5 pm to 5:30 am", "17:00", "05:30"))
        assertEquals(LocalDateTime.of(2026, 12, 27, 8, 0), end("shaadi shaam 7 se subah 8 baje tak", "19:00", "08:00"))
        assertEquals(LocalDateTime.of(2026, 12, 26, 19, 0), end("party 5 to 7", "17:00", "07:00"))
        assertEquals(LocalDateTime.of(2026, 12, 26, 18, 0), end("class 9 am to 6", "09:00", "06:00"))
        assertEquals(LocalTime.of(16, 30), DateCheck.parseTime("4.30 pm"))
        assertEquals(LocalTime.of(16, 0), DateCheck.parseTime("16:00:00+05:30"))
    }

    @Test fun `a line is never tied to a series`() {
        agenda.seed("Piano", "2026-12-26T11:00", repeats = true)
        save("Piano on Saturday at 11, bring books", "text" to "Piano on Saturday at 11, bring books", "title" to "Piano", "date" to "2026-12-26", "time" to "11:00")
        assertTrue("bring books" in notes.all().single().body && !EventLine.hasEntry(notes.all().single().body))
        assertTrue(links.map.isEmpty() && agenda.map.size == 1)
    }

    @Test fun `a deleted note comes back as the same note, and undo can be tried again`() {
        dentist()
        val broken = object : EditableAgenda by agenda { override fun remove(before: Entry) = false }
        val card = cards.first() as Card.Added
        tools("delete the note").run("delete_note", mapOf("note_id" to 1))
        assertFalse(ChangeApplier(notes, broken, links).apply(proposal()))
        assertFalse(ChangeApplier(notes, broken, links).undo(card))
        assertEquals(dentistLine, notes.get(card.noteId)!!.body)
        assertTrue(applier().undo(card))
        assertTrue(notes.all().isEmpty() && agenda.map.isEmpty())
    }

    @Test fun `the same long message is added once`() {
        val message = "School trip on Tuesday at 9.\n" + (1..9).joinToString("\n") { "Bring item $it" }
        repeat(2) { save(message, "text" to "\$MESSAGE", "title" to "School trip", "date" to "2026-12-29", "time" to "09:00") }
        assertEquals(1, Regex("Bring item 4").findAll(notes.all().single().body).count())
        assertTrue(cards.last() is Card.Duplicate)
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
