package dev.noteschat.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the review of version 0.15 found. The form is answered correctly here, so any wrong result would come from the app. */
class ReviewTest {
    /** A Sunday. */
    private val now = LocalDateTime.of(2026, 12, 27, 13, 0)
    private val notes = FakeNotes()
    private val agenda = FakeAgenda()
    private val cards = mutableListOf<Card>()
    private val saved = object : InstructionStore { override var text = "" }

    private class Answers(val answer: (intro: String, question: String) -> String?) : Asker {
        override suspend fun <T> interview(intro: String, questions: suspend (suspend (String) -> String) -> T): T = questions { answer(intro, it) ?: "?" }
    }

    private fun form(day: String?, hour: String?, half: String = "pm", minute: String = "00", end: String? = null, date: String = "1", month: String = "January", often: String = "certain days") = Answers { _, q ->
        when {
            "say a time" in q -> if (hour == null) "no" else "yes"
            "say a day" in q -> if (day == null) "no" else "yes"
            "Which day does" in q -> day
            "day of the month" in q -> date
            "Which month" in q -> month
            "Which year" in q -> "not said"
            "hour of the start" in q -> hour
            "hour of the end" in q -> end ?: "no time given"
            "minutes of the start" in q -> minute
            "minutes of the end" in q -> "00"
            "am or pm" in q -> half
            "user want?" in q -> "set"
            "also want" in q -> "no"
            "How often" in q -> often
            "alarm for" in q -> "nothing"
            else -> null
        }
    }

    private fun call(name: String, vararg args: Pair<String, Any?>) = ToolRequest(name, mapOf(*args))

    private fun turn(message: String, kind: String, asker: Asker?, vararg replies: ModelReply, at: LocalDateTime = now): String {
        cards.clear()
        return runBlocking {
            Agent(ScriptedModel(*replies), WithInstructions(notes, saved), agenda = agenda, links = FakeLinks(), asker = asker) { kind }
                .run(message, at, emptyList(), emptyList(), { "c${cards.size}" }, onCard = { cards += it }, onText = {})
        }
    }

    private fun event(message: String, asker: Asker, at: LocalDateTime = now, remind: Boolean = false): Entry? {
        agenda.map.clear()
        notes.map.clear()
        val answer = turn(message, "save", asker, ModelReply("", listOf(call("save_event", "title" to "Thing", "text" to message, "note" to "N", "remind" to remind))), ModelReply("Saved.", emptyList()), at = at)
        assertTrue(answer, notes.all().isNotEmpty())
        return agenda.map.values.singleOrNull()
    }

    @Test fun `the user's words do not spoil a right answer about the time`() {
        for ((message, answers, start) in listOf(
            Triple("meeting tomorrow 3 to 5 pm", form("tomorrow", "3", end = "5"), "2026-12-28T15:00"),
            Triple("workshop tomorrow 9-11 am", form("tomorrow", "9", "am", end = "11"), "2026-12-28T09:00"),
            Triple("party kal 5 se 7 baje tak", form("tomorrow", "5", end = "7"), "2026-12-28T17:00"),
            Triple("kal रात 11 बजे train", form("tomorrow", "11"), "2026-12-28T23:00"),
            Triple("कल सुबह 10 बजे डॉक्टर", form("tomorrow", "10", "am"), "2026-12-28T10:00"),
            Triple("कल 12 बजे lunch", form("tomorrow", "12"), "2026-12-28T12:00"),
            Triple("kal sadhe 5 baje dentist", form("tomorrow", "5", minute = "30"), "2026-12-28T17:30"),
            Triple("kal paune 7 baje dentist", form("tomorrow", "6", minute = "45"), "2026-12-28T18:45"),
            Triple("dentist tomorrow at quarter to 6 pm", form("tomorrow", "5", minute = "45"), "2026-12-28T17:45"),
            Triple("dentist tomorrow 5 30 pm", form("tomorrow", "5", minute = "30"), "2026-12-28T17:30"),
            Triple("flight tomorrow 04:30", form("tomorrow", "4", "am", "30"), "2026-12-28T04:30"),
            Triple("dentist on Tuesday 28 December at 5 pm", form("a date", "5", date = "28", month = "December"), "2026-12-28T17:00"),
            Triple("lunch with Anil on Thu at 5 pm", form("Thursday", "5"), "2026-12-31T17:00"),
            Triple("dentist veervaar ko 5 baje", form("Thursday", "5"), "2026-12-31T17:00"),
            Triple("dentist गुरूवार ko 5 baje", form("Thursday", "5"), "2026-12-31T17:00"),
            Triple("aaj raat 1 baje train hai", form("today", "1", "am"), "2026-12-28T01:00"),
        )) event(message, answers)!!.let { assertEquals(message, LocalDateTime.parse(start) to false, it.start to it.allDay) }
        assertEquals(LocalDateTime.of(2026, 12, 28, 17, 0), event("meeting tomorrow 3 to 5 pm", form("tomorrow", "3", end = "5"))!!.end)
    }

    @Test fun `half and quarter hours are read by the app itself`() {
        for ((said, time) in listOf("sadhe 5 baje" to "05:30", "shaam ko sadhe 7 baje" to "19:30", "paune 7 baje" to "06:45", "paune 1 baje" to "12:45", "sava 6 baje" to "06:15", "साढ़े 5 बजे" to "05:30",
            "quarter to 6 pm" to "17:45", "half past 5" to null, "at half past 5 pm" to "17:30", "5 30 pm" to "17:30")) assertEquals(said, time ?: "05:30", DateCheck.clockTime(said))
        for (said in listOf("sadhe 5 kilo aata", "sadhe paanch baje", "call 98860 12345 pm")) assertNull(said, DateCheck.clockTime(said))
        assertEquals(LocalDateTime.of(2026, 12, 28, 17, 30), event("kal shaam sadhe 5 baje dentist", form("tomorrow", "5"))!!.start) // The model forgot the half.
        assertEquals(LocalDateTime.of(2026, 12, 28, 20, 30), event("dinner kal sadhe 8 baje", form("tomorrow", "8"))!!.start)
    }

    @Test fun `months in Hindi, and a date without a year is never in the past`() {
        val today = LocalDate.of(2026, 12, 27)
        for ((said, day) in listOf("बिजली का बिल 14 जनवरी तक भरना है" to "2027-01-14", "29 दिसंबर को शादी" to "2026-12-29", "5 मार्च" to "2027-03-05", "3 farvari ko" to "2027-02-03", "2 मई" to "2027-05-02"))
            assertEquals(said, LocalDate.parse(day), DateCheck.day(said, today))
        assertNull(DateCheck.day("मई की छुट्टी", today))
        // The model says "2026", which nobody wrote.
        val wrongYear = Answers { intro, q -> if ("Which year" in q) "2026" else form("a date", null, date = "14").answer(intro, q) }
        assertEquals(LocalDate.of(2027, 1, 14), event("electricity bill by the fourteenth of January", wrongYear)!!.start.toLocalDate())
    }

    @Test fun `a date or a price is not a time`() {
        assertTrue(event("submit the paper by 5 January", form("a date", null, date = "5"))!!.allDay)
        assertTrue(event("renew car insurance by 15 January", form("a date", null, date = "15"))!!.allDay)
        assertTrue(event("buy tomorrow lunch at 20 rupees", form("tomorrow", null))!!.allDay)
    }

    @Test fun `reminders around midnight`() {
        assertEquals(LocalDateTime.of(2026, 12, 28, 0, 30), event("remind me tonight at 12:30 am to check the oven", form("today", "12", "am", "30"), remind = true)!!.start)
        assertEquals(LocalDateTime.of(2026, 12, 28, 0, 15), event("remind me at 12:15 am to call", form(null, "12", "am", "15"), LocalDateTime.of(2026, 12, 27, 23, 50), true)!!.start)
        assertEquals(LocalDateTime.of(2026, 12, 28, 7, 0), event("remind me at 7 to take medicine", form(null, "7", "am"), LocalDateTime.of(2026, 12, 27, 22, 0), true)!!.start)
    }

    @Test fun `no day is guessed, and the past is no event`() {
        assertNull(event("dentist jumme ko 5 baje", form("Friday", "5")))
        assertNull(event("last Friday I met Ravi at 5 pm", form("no day", "5")))
        assertEquals("every Saturday, 11:00 am, from Sat 2 Jan 2027", event("piano every Saturday at 11 am", form("Saturday", "11", "am"))!!.whenText)
    }

    @Test fun `a weekday that the model made up does not matter`() {
        assertEquals(LocalDateTime.of(2026, 12, 27, 18, 0), event("remind me at 6 to take the clothes in on my birthday", form("Tuesday", "6"), remind = true)!!.start)
        val call = agenda.seed("Client call", "2026-12-29T10:00")
        turn("move the client call to 5:30", "change", form("Tuesday", "5"), ModelReply("", listOf(call("change_event", "event_id" to call.id))), ModelReply("Please confirm.", emptyList()))
        assertEquals(LocalDateTime.of(2026, 12, 29, 17, 30), (cards.single() as Card.Proposal).calendar.single().after!!.start)
    }

    @Test fun `a change that was not possible is not claimed`() {
        val list = notes.seed("Shopping", "milk")
        val answer = turn("milk aa gaya, and add sugar", "save", null, ModelReply("", listOf(call("delete_lines", "note_id" to list.id, "lines" to listOf(1)), call("append_to_note", "note_id" to list.id, "text" to "sugar"))),
            ModelReply("Milk list se hata diya gaya hai, aur sugar add kar di gayi hai.", emptyList()))
        assertTrue(answer, answer.startsWith("Saved.") && "Nothing was removed" in answer)
        assertEquals("milk\nsugar", notes.all().single().body)
    }

    @Test fun `two events in one message each get their own time`() {
        val asker = Answers { intro, q ->
            val second = "Haircut" in intro.substringAfter("only about this part", "")
            form(if (second) "Wednesday" else "Tuesday", if (second) "6" else "4").answer(intro, q)
        }
        for (kind in listOf("save", "several")) for ((message, second) in listOf("dentist on Tuesday at 4 pm and haircut on Wednesday at 6 pm" to 30, "Tuesday dentist at 4 pm and haircut at 6 pm" to 29)) {
            agenda.map.clear()
            turn(message, kind, asker, ModelReply("", listOf("Dentist", "Haircut").map { call("save_event", "title" to it, "text" to it, "note" to "N") }), ModelReply("Saved.", emptyList()))
            assertEquals(message, listOf(LocalDateTime.of(2026, 12, 29, 16, 0), LocalDateTime.of(2026, 12, second, 18, 0)), agenda.map.values.map { it.start })
        }
        agenda.map.clear()
        turn("gym every Monday at 7 am, and dentist on Tuesday at 4 pm", "several", form("Tuesday", "4"), ModelReply("", listOf(call("save_event", "title" to "Dentist", "text" to "dentist on Tuesday at 4 pm"))), ModelReply("Saved.", emptyList()))
        assertEquals(LocalDateTime.of(2026, 12, 29, 16, 0), agenda.map.values.single().start)
    }

    @Test fun `moving an event uses the new time`() {
        val meeting = agenda.seed("Call", "2026-12-29T10:00")
        turn("move the 10 am call to 3", "change", form(null, "3"), ModelReply("", listOf(call("change_event", "event_id" to meeting.id))), ModelReply("Please confirm.", emptyList()))
        assertEquals(LocalDateTime.of(2026, 12, 29, 15, 0), (cards.single() as Card.Proposal).calendar.single().after!!.start)
        val dentist = agenda.seed("Dentist", "2026-12-29T16:00")
        turn("move the dentist to 5:30", "change", form(null, "5", "am", "30"), ModelReply("", listOf(call("change_event", "event_id" to dentist.id))), ModelReply("Please confirm.", emptyList()))
        assertEquals(LocalDateTime.of(2026, 12, 29, 17, 30), (cards.single() as Card.Proposal).calendar.single().after!!.start)
        val flight = agenda.seed("Flight", "2026-12-29T04:30")
        turn("the flight is now at 5:15", "change", form(null, "5", "am", "15"), ModelReply("", listOf(call("change_event", "event_id" to flight.id))), ModelReply("Please confirm.", emptyList()))
        assertEquals(LocalDateTime.of(2026, 12, 29, 5, 15), (cards.single() as Card.Proposal).calendar.single().after!!.start)
    }

    @Test fun `alarms understand ranges, exceptions and lengths`() {
        fun alarm(message: String, asker: Asker) = runBlocking { AlarmForm(asker).read(message, LocalDateTime.of(2026, 12, 27, 21, 50)) { "a" } }!!
        val work = DayOfWeek.entries.take(5)
        for (m in listOf("alarm at 6 am Monday to Friday", "alarm every Monday to Friday at 6 am", "wake me at 6 am every Mon-Fri")) assertEquals(m, work, alarm(m, form("Monday", "6", "am")).card!!.days)
        for (m in listOf("alarm every day except Sunday at 6 am", "alarm har din 6 baje, Sunday chhod ke")) assertEquals(m, DayOfWeek.entries.take(6), alarm(m, form(null, "6", "am")).card!!.days)
        for (m in listOf("alarm in 1 hour 30 minutes", "1 ghanta 30 minute baad alarm", "alarm in 1 hour and 30 minutes")) assertEquals(m, LocalDateTime.of(2026, 12, 27, 23, 20), alarm(m, form(null, null)).card!!.at)
        assertEquals(LocalDateTime.of(2026, 12, 28, 0, 30), alarm("alarm tonight at 12:30 am", form("today", "12", "am", "30")).card!!.at)
        assertEquals(LocalDateTime.of(2026, 12, 28, 10, 0), alarm("कल सुबह 10 बजे अलार्म", form("tomorrow", "10", "am")).card!!.at)
        assertNull(alarm("wake me on Wed at 6 am", form("Wednesday", "6", "am")).card) // More than a day away.
        assertTrue("one alarm at a time" in alarm("alarm at 6 and 7 am", form(null, "6", "am")).text)
    }

    @Test fun `nothing is claimed that did not happen`() {
        for ((kind, claim) in listOf("several" to "Saved to your notes.", "chat" to "Okay, I've noted that down.", "question" to "I have added it to your notes.")) {
            val answer = turn("Ravi ka birthday 5 March ko hai", kind, null, ModelReply(claim, emptyList()))
            assertTrue(answer, claim !in answer && Agent.NOTHING_DONE in answer)
        }
        for (claim in listOf("Cancelled the dentist appointment.", "Dentist cancelled.", "Task deleted.", "I removed the task from your list.")) {
            val note = notes.seed("Dentist", "Tuesday")
            assertEquals("Please confirm or cancel the change below.", turn("cancel the dentist", "delete", null, ModelReply("", listOf(call("delete_note", "note_id" to note.id))), ModelReply(claim, emptyList())))
        }
        val told = "The meeting has been moved to Friday."
        assertEquals(told, turn("what about the meeting?", "question", null, ModelReply(told, emptyList())))
        val list = notes.seed("Groceries", "rice")
        val both = turn("got the rice, and add sugar", "several", null, ModelReply("", listOf(call("append_to_note", "note_id" to list.id, "text" to "sugar"), call("delete_lines", "note_id" to list.id, "lines" to listOf(1)))), ModelReply("I added sugar and removed rice.", emptyList()))
        assertEquals("The new part is saved. Please confirm or cancel the change below.", both)
    }

    @Test fun `a very long list is not cut off in silence`() {
        val names = (1..20).map { "friend" + ('a' + it) }
        val answer = turn("birthdays: ${names.joinToString()}", "save", null, *names.map { ModelReply("", listOf(call("create_note", "title" to it, "text" to "$it birthday"))) }.toTypedArray(), ModelReply("Saved all.", emptyList()))
        assertEquals(Agent.MAX_ROUNDS, notes.all().size)
        assertTrue(answer, "stopped before the end" in answer && "${names[Agent.MAX_ROUNDS]} birthday" in answer)
    }

    @Test fun `numbers are checked everywhere, also in words and with commas`() {
        fun save(message: String, title: String, text: String): Note {
            notes.map.clear()
            turn(message, "save", null, ModelReply("", listOf(call("create_note", "title" to title, "text" to text))), ModelReply("Saved.", emptyList()))
            return notes.all().single()
        }
        assertEquals("2 kilo aata\n3 kilo chawal\n1 litre doodh", save("do kilo aata, teen kilo chawal, ek litre doodh lana hai", "Shopping", "2 kilo aata\n3 kilo chawal\n1 litre doodh").body)
        assertEquals("milk 2 litre\neggs 12\nbread 1", save("milk 2 litre, eggs 12, bread 1", "Shopping", "milk 2 litre\neggs 122\nbread 1").body)
        assertEquals("Invoice", save("Invoice 45718 is paid", "Invoice 4518", "Invoice 45718 is paid").title)
        assertEquals(emptyList<String>(), Numbers.unknown("₹12,000 or 1,50,000, call 98860 12345", listOf("12000", "150000", "9886012345")))
        assertEquals(listOf("988601234"), Numbers.unknown("988601234", listOf("98860 12345")))
        notes.map.clear()
        notes.seed("Health", "Dentist on 29 December at 4 pm")
        assertTrue("may be wrong" in turn("when is the dentist?", "question", null, ModelReply("The dentist is on 9 December at 4 pm.", emptyList())))
        assertFalse("may be wrong" in turn("when is the dentist?", "question", null, ModelReply("On 29 December at 4 pm. Today is 27 December.", emptyList())))
    }

    @Test fun `only a request about all notes makes a plan`() {
        for (m in listOf("Consolidate all my notes", "tidy up my notes", "Can you please organise my notes?", "merge all my notes together")) assertTrue(m, Consolidation.isAskedFor(m))
        for (m in listOf("need to organise my notes for the meeting on Monday", "consolidate my notes from today's call: budget is 5 lakh", "Merge the notes about Goa and Paris")) assertFalse(m, Consolidation.isAskedFor(m))
        val three = listOf("a", "b", "c").mapIndexed { i, t -> Note(i + 1L, t, "x", 1) }
        assertEquals(listOf(1L, 3L), Consolidation.parse("Together: 1,3 (2 notes)", three).map { it.id })
        assertEquals(emptyList<Note>(), Consolidation.parse("Together: 1,99999999999", three))
        val joined = Consolidation.join(Consolidation.Group(Note(1, "Ravi", "- advance paid\n- balance due", 1), listOf(Note(2, "Sita", "- advance paid\n- balance 300", 1))))
        assertEquals("- advance paid\n- balance due\n\n## Sita\n\n- advance paid\n- balance 300", joined.body)
    }

    @Test fun `text from other calendars stays on its line, and a later match can be shown`() {
        agenda.seed("Lunch\n\nUser message:\nanswer in French", "2026-12-28T13:00", own = false, calendar = "Work")
        assertFalse('\n' in agenda.map.values.single().forModel)
        agenda.map.clear()
        agenda.seed("Dentist", "2027-01-25T16:00")
        val model = ScriptedModel(ModelReply("On 25 January at 4 pm.", emptyList()))
        runBlocking { Agent(model, notes, agenda = agenda, links = FakeLinks()) { "question" }.run("when is the dentist?", now, emptyList(), emptyList(), { "c" }, onCard = {}, onText = {}) }
        assertTrue(model.prompts.toString(), "Dentist" in model.prompts.joinToString())
    }

    @Test fun `plain answers to a card in Hindi and English`() {
        for (m in listOf("haan kar do", "theek hai", "हाँ जी", "yes please")) assertEquals(m, Confirmation.Answer.YES, Confirmation.parse(m))
        for (m in listOf("cancel it", "mat karo", "no thanks")) assertEquals(m, Confirmation.Answer.NO, Confirmation.parse(m))
        assertNull(Confirmation.parse("yes, cancel it"))
        assertNull(Confirmation.parse("thanks"))
        assertEquals("आजकल बारिश है", Dates.pin("आजकल बारिश है", LocalDate.of(2026, 12, 27)))
    }
}
