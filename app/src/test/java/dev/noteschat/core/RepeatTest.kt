package dev.noteschat.core

import java.time.DayOfWeek.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepeatTest {
    /** A Friday. */
    private val now = LocalDateTime.of(2026, 12, 25, 13, 0)
    private val today = now.toLocalDate()

    private fun words(message: String, said: LocalDate? = null): String {
        assertTrue(message, Repeat.isAsked(message))
        val asked = Repeat.read(message, said, today)
        return asked.repeat?.words(said ?: today) ?: "no"
    }

    @Test fun `the user's words give the rule`() {
        for ((message, rule) in listOf(
            "remind me every day at 9 pm to take my pills" to "every day",
            "roz raat 9 baje dawai yaad dilana" to "every day",
            "recurring reminder at 9 pm to lock the door" to "every day",
            "remind me daily to drink water" to "every day",
            "remind me every day to study for the test on Monday" to "every day",
            "set a recurring reminder at 6:30 am on Sunday, Tuesday, Thursday and Saturday. This never ends." to "every Tuesday, Thursday, Saturday and Sunday",
            "har mangalwar aur guruwar 5 baje tennis yaad dilana" to "every Tuesday and Thursday",
            "remind me every Mon and Fri at 8 to water the plants" to "every Monday and Friday",
            "remind me Monday to Friday at 9 am to log hours" to "Monday to Friday",
            "remind me on weekdays at 9" to "Monday to Friday",
            "remind me every day except Sunday at 7" to "every Monday, Tuesday, Wednesday, Thursday, Friday and Saturday",
            "yoga on weekends at 8" to "every Saturday and Sunday",
            "remind me every other day to run" to "every 2 days",
            "remind me every 3 weeks on Monday to change the filter" to "every 3 weeks on Monday",
            "remind me every alternate Saturday to clean the car" to "every 2 weeks on Saturday",
            "remind me every week to call mummy" to "every Friday",
            "remind me weekly to call mummy" to "every Friday",
            "remind me on the 5th of every month to pay rent" to "every month on the 5th",
            "har mahine ki 5 tarikh ko rent yaad dilana" to "every month on the 5th",
            "remind me every month on the 22nd at 10 am" to "every month on the 22nd",
            "remind me every 3 months on the 1st to service the RO" to "every 3 months on the 1st",
            "remind me on the first of every month" to "every month on the 1st",
            "remind me every day until 5 January to take the antibiotic" to "every day until 5 Jan 2027",
            "remind me every day for 10 days to take the antibiotic" to "every day until 3 Jan 2027",
            "remind me every Tuesday until Friday 29 January at 6" to "every Tuesday until 29 Jan 2027",
        )) assertEquals(message, rule, words(message))
        assertEquals("every year on 12 March", words("remind me every year on 12 March about the anniversary", LocalDate.of(2027, 3, 12)))
        assertEquals("every month on the 9th", words("remind me every month to pay the maid", LocalDate.of(2027, 1, 9)))
    }

    @Test fun `what has no simple rule is not guessed`() {
        for (message in listOf("remind me every 2 hours to drink water", "remind me twice a day to take pills", "remind me on the last day of every month", "remind me every first Monday of the month",
            "remind me every month to pay rent", "remind me every year about the insurance")) assertEquals(message, "no", words(message))
    }

    @Test fun `a single day is not a series`() {
        for (message in listOf("remind me on Monday at 9", "remind me this weekend to clean", "remind me to send the monthly report on Friday", "trip from Monday to Wednesday", "repeat the blood test on Monday",
            "remind me to call Ravi tomorrow", "weekly sync Monday at 10")) assertFalse(message, Repeat.isAsked(message))
    }

    @Test fun `a rule is written and read back`() {
        for ((rule, text) in listOf(
            Repeat(Repeat.Unit.DAY) to "FREQ=DAILY", Repeat(Repeat.Unit.WEEK, 2, listOf(TUESDAY, THURSDAY)) to "FREQ=WEEKLY;INTERVAL=2;BYDAY=TU,TH",
            Repeat(Repeat.Unit.MONTH, dayOfMonth = 5) to "FREQ=MONTHLY;BYMONTHDAY=5", Repeat(Repeat.Unit.YEAR) to "FREQ=YEARLY",
        )) {
            assertEquals(text, rule.rule(false))
            assertEquals(rule, Repeat.parse(text))
        }
        for (allDay in listOf(true, false)) Repeat(Repeat.Unit.DAY, until = LocalDate.of(2027, 1, 5)).let { assertEquals(it, Repeat.parse(it.rule(allDay))) }
        assertEquals(Repeat(Repeat.Unit.WEEK, 1, listOf(MONDAY)), Repeat.parse("FREQ=WEEKLY;WKST=SU;BYDAY=MO"))
        assertEquals("every Friday", Repeat.parse("FREQ=WEEKLY")!!.words(today))
        for (other in listOf("FREQ=MONTHLY;BYDAY=1MO", "FREQ=DAILY;COUNT=5", "FREQ=HOURLY", "nonsense")) assertNull(other, Repeat.parse(other))
    }

    @Test fun `it begins at the next time that fits`() {
        fun first(r: Repeat, time: String) = "${r.first(today, LocalTime.parse(time), now)}"
        assertEquals("2026-12-25T21:00", first(Repeat(Repeat.Unit.DAY), "21:00"))
        assertEquals("2026-12-26T09:00", first(Repeat(Repeat.Unit.DAY), "09:00"))
        assertEquals("2026-12-29T18:00", first(Repeat(Repeat.Unit.WEEK, 1, listOf(TUESDAY, THURSDAY)), "18:00"))
        assertEquals("2026-12-31T10:00", first(Repeat(Repeat.Unit.MONTH, dayOfMonth = 31), "10:00"))
        assertNull(Repeat(Repeat.Unit.DAY, until = today).first(today, LocalTime.of(9, 0), now))
    }

    private val notes = FakeNotes(); private val agenda = FakeAgenda(); private val links = FakeLinks(); private val cards = mutableListOf<Card>()
    private fun tools(message: String, kind: Kind = Kind.SEVERAL) = NoteTools(notes, message, today, emptyList(), { "c${cards.size}" }, null, kind, agenda = agenda, links = links, now = now) { cards += it }
    private fun save(message: String, vararg args: Pair<String, Any?>) = tools(message).run("save_event", mapOf("text" to message, "title" to "Pills", "remind" to true, *args))

    @Test fun `a recurring reminder is one entry, with one undo`() {
        val result = save("remind me every Tuesday and Thursday at 6 pm to take pills", "date" to "2026-12-29", "time" to "18:00")
        assertEquals("$result", "Saved in the note and the calendar", result["status"])
        val entry = agenda.map.values.single()
        assertEquals("every Tuesday and Thursday, 6:00 pm, from Tue 29 Dec 2026", entry.whenText)
        assertTrue(entry.reminder && entry.repeats && entry.alertMinutes == 0)
        assertTrue(notes.all().single().body, "(every Tuesday and Thursday, 6:00 pm, from Tue 29 Dec 2026, calendar entry created)" in notes.all().single().body)
        // The same again adds nothing.
        save("remind me every Tuesday and Thursday at 6 pm to take pills", "date" to "2026-12-29", "time" to "18:00")
        assertEquals(1, agenda.map.size)
        assertTrue(ChangeApplier(notes, agenda, links).undo(cards.first() as Card.Added))
        assertTrue(agenda.map.isEmpty() && notes.all().isEmpty() && links.map.isEmpty())
    }

    @Test fun `without a time it asks for nothing, and says when it alerts`() {
        save("remind me every day to take pills")
        assertEquals("2026-12-26T09:00", "${agenda.map.values.single().start}")
        tools("garbage truck comes every Monday").run("save_event", mapOf("text" to "garbage truck comes every Monday", "title" to "Garbage", "date" to "2026-12-28"))
        assertEquals(1, agenda.map.size)
    }

    @Test fun `what can't be repeated stays in the note, with the reason`() {
        val t = tools("remind me every 2 hours to drink water")
        t.run("save_event", mapOf("text" to "drink water", "title" to "Water", "remind" to true))
        assertTrue(agenda.map.isEmpty() && notes.all().size == 1)
        assertTrue("only in your notes" in t.noEntry!!)
    }

    @Test fun `a series can be deleted after the user confirms, but not moved`() {
        save("remind me every day at 9 pm to take pills", "time" to "21:00")
        val id = agenda.map.keys.single()
        assertNotNull(tools("move pills to 10").run("change_event", mapOf("event_id" to id, "time" to "22:00"))["error"])
        val said = tools("stop the pills reminder").run("cancel_event", mapOf("event_id" to id))
        assertTrue("$said", "all its days" in "${said["tell the user"]}")
        assertEquals(1, agenda.map.size)
        assertTrue(ChangeApplier(notes, agenda, links).apply(cards.last() as Card.Proposal))
        assertTrue(agenda.map.isEmpty())
    }

    @Test fun `while the calendar is not open, a series waits too`() {
        agenda.open = false
        save("remind me every day at 9 pm to take pills", "time" to "21:00")
        agenda.open = true
        // Three days later it begins at the next day.
        val done = ChangeApplier(notes, agenda, links).schedule(cards.filterIsInstance<Card.Unscheduled>().single(), now.plusDays(3))!!
        assertEquals("2026-12-28T21:00", "${done.entry.start}")
        assertEquals(done.entry.rule, Repeat(Repeat.Unit.DAY))
    }
}
