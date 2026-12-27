package dev.noteschat.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers by the first key that the question contains. */
class FakeAsker(private vararg val answers: Pair<String, String>) : Asker {
    val asked = mutableListOf<String>()
    override suspend fun <T> interview(intro: String, questions: suspend (suspend (String) -> String) -> T): T =
        questions { q -> asked += intro + q; answers.firstOrNull { it.first in q }?.second ?: "?" }
}

class WhenFormTest {
    /** The Sunday and the messages of the log from the phone. */
    private val now = LocalDateTime.of(2026, 12, 27, 18, 15)
    private fun fill(message: String, vararg answers: Pair<String, String>, change: Entry? = null, about: String? = null) =
        runBlocking { WhenForm(FakeAsker(*answers)).fill(message, now, about, change) }

    @Test fun `the pieces make a date and a time`() {
        val said = fill("wedding on the fourth of Feb, half past seven in the evening", "Which day does" to "A date.", "day of the month" to "4", "Which month" to "February",
            "Which year" to "not said", "hour" to "7", "are the minutes" to "30", "am or pm" to "PM")
        assertEquals(When(LocalDate.of(2027, 2, 4), LocalTime.of(19, 30), null), said)
    }

    @Test fun `the user's own words win over wrong answers`() {
        val wrong = arrayOf("Which day does" to "a date", "day of the month" to "8", "Which month" to "December", "Which year" to "2026", "hour" to "2", "are the minutes" to "00", "am or pm" to "pm")
        assertEquals(When(LocalDate.of(2026, 12, 28), LocalTime.of(17, 0), null), fill("remind me to start reviewing papers for ISCA on 28 December at 5pm", *wrong))
        assertEquals(When(LocalDate.of(2026, 12, 27), LocalTime.of(20, 0), null), fill("remind me to call papa tonight at 8pm", *wrong))
    }

    @Test fun `the model says which half of the day it is, if the user does not`() {
        assertEquals(LocalTime.of(20, 0), fill("dinner tomorrow at 8", "Which day does" to "tomorrow", "hour" to "8", "are the minutes" to "00", "am or pm" to "pm").time)
        assertEquals(LocalTime.of(8, 0), fill("school bus tomorrow at 8", "Which day does" to "tomorrow", "hour" to "8", "are the minutes" to "00", "am or pm" to "am").time)
    }

    @Test fun `weekdays, other days, minutes and ends`() {
        assertEquals(LocalDate.of(2027, 1, 3), fill("on Sunday", "Which day does" to "Sunday").date)
        assertEquals(LocalDate.of(2026, 12, 31), fill("two days before the second", "Which day does" to "another day", "Which of these" to "Thursday 31 December").date)
        assertEquals(LocalTime.of(5, 42), fill("train 0542", "Which day does" to "no day", "hour" to "5", "are the minutes" to "other", "minute exactly" to "42", "am or pm" to "am").time)
        val party = fill("party tomorrow 5 to 7", "Which day does" to "tomorrow", "hour of the start" to "5", "hour of the end" to "7", "are the minutes" to "00", "am or pm" to "pm")
        assertEquals(LocalTime.of(19, 0), party.end)
        assertNull(fill("buy milk", "Which day does" to "no day", "hour" to "no time given").let { it.date ?: it.time ?: it.end })
        assertNull(fill("on the thirty-first of Feb", "Which day does" to "a date", "day of the month" to "31", "Which month" to "February", "Which year" to "2027").date)
    }

    @Test fun `nothing is made up when the message does not say it`() {
        assertNull(fill("Kavya's sports day is on the ninth of January", "say a time" to "no", "Which day does" to "a date", "day of the month" to "9", "Which month" to "January", "Which year" to "2027", "hour" to "6").time)
        assertNull(fill("remind me at 6 to take the clothes in", "say a day" to "no", "hour" to "6", "are the minutes" to "00", "am or pm" to "pm").date)
        assertNull(fill("remind me at 6 to take the clothes in", "Which day does" to "Sunday", "hour" to "6", "are the minutes" to "00", "am or pm" to "pm").date)
        assertEquals(LocalTime.of(5, 40), fill("train at twenty to six", "Which day does" to "today", "hour" to "5", "are the minutes" to "40", "am or pm" to "am").time)
        assertEquals("05:40", DateCheck.clockTime("flight to Pune on 2 January at 5:40 am"))
    }

    @Test fun `for a change, the old day is not the new one`() {
        val old = Entry(1, "Dentist", LocalDateTime.of(2026, 12, 29, 16, 0), LocalDateTime.of(2026, 12, 29, 17, 0))
        val moved = fill("move the Tuesday dentist to Thursday same time", "Which day does" to "Thursday", "hour" to "no time given", change = old)
        assertEquals(When(LocalDate.of(2026, 12, 31), null, null), moved)
        assertEquals(When(null, LocalTime.of(17, 30), null), fill("move the Tuesday dentist to 5:30", "Which day does" to "same day", "hour" to "5", "are the minutes" to "30", "am or pm" to "pm", change = old))
    }

    @Test fun `each interview is short`() = runBlocking {
        val asker = FakeAsker("Which day does" to "a date", "day of the month" to "31", "Which month" to "December", "Which year" to "not said", "hour" to "5", "are the minutes" to "other", "minute exactly" to "42", "am or pm" to "pm")
        WhenForm(asker).fill("x".repeat(5000), now)
        // Far below the 2,048 tokens after which the phone's GPU mixes up digits, even at two characters for each token.
        assertTrue(asker.asked.first().length + asker.asked.drop(1).sumOf { it.substringAfterLast("\n\n").length } < 4000)
    }

    // The whole way, as on the phone

    private val notes = FakeNotes()
    private val agenda = FakeAgenda()
    private val cards = mutableListOf<Card>()
    private val form = FakeAsker("Which day does" to "today", "hour" to "8", "are the minutes" to "00", "am or pm" to "pm", "Which kind" to "save")

    private fun turn(message: String, decision: String, vararg replies: ModelReply, earlier: List<String> = emptyList()) = runBlocking {
        val model = object : ChatModel {
            val left = replies.toMutableList()
            override suspend fun sendUser(text: String, onText: (String) -> Unit) = left.removeFirst()
            override suspend fun sendToolResults(results: List<ToolResult>, onText: (String) -> Unit) = left.removeFirst()
        }
        Agent(model, notes, agenda = agenda, links = FakeLinks(), asker = form) { decision }.run(message, now, emptyList(), emptyList(), { "c${cards.size}" }, earlier = earlier, onCard = { cards += it }, onText = {})
    }

    private fun call(name: String, vararg args: Pair<String, Any?>) = ModelReply("", listOf(ToolRequest(name, mapOf(*args))))

    @Test fun `the garbled reminders from the phone come out right`() {
        turn("remind me to call papa tonight at 8pm", "The user wants to set a reminder:",
            call("save_event", "date" to "206-1-27", "time" to "208:000", "text" to "remind me call papa", "title" to "Call Papa", "remind" to true, "note" to "Reminders"), ModelReply("Saved.", emptyList()))
        turn("remind me to start reviewing papers for ISCA on 28 December at 5pm", "save",
            call("save_event", "date" to "26-1-2-8", "time" to "17:000", "text" to "remind me to start reviewing papers for ISCA on 8 December at 5pm", "title" to "Reviewing papers for ISCA", "remind" to true, "note" to "Reminders"), ModelReply("Saved.", emptyList()))
        assertEquals(listOf(LocalDateTime.of(2026, 12, 27, 20, 0), LocalDateTime.of(2026, 12, 28, 17, 0)), agenda.map.values.map { it.start })
        val body = notes.all().single().body
        assertTrue(body, "ISCA on 28 December at 5pm (Mon 28 Dec 2026, 5:00 pm, calendar entry created)" in body)
        assertFalse("on 8 December" in body)
    }

    @Test fun `a wrong digit never gets into a note`() {
        turn("The plumber's number is 98860 12345", "save", call("create_note", "title" to "Plumber", "text" to "Plumber's number is 9886 12345"), ModelReply("Saved.", emptyList()))
        assertEquals("The plumber's number is 98860 12345", notes.all().single().body)
        // A number from the chat before is right, too.
        turn("yes, add it", "save", call("create_note", "title" to "Wifi", "text" to "Wifi code 4471"), ModelReply("Saved.", emptyList()), earlier = listOf("The wifi code is 4471"))
        assertEquals("Wifi code 4471", notes.all().last { it.title == "Wifi" }.body)
    }

    @Test fun `an answer with a wrong number comes with the line itself`() {
        notes.seed("Wifi", "Guest wifi password is mango-4471")
        val wrong = turn("guest wifi password?", "question", ModelReply("It is mango-44771.", emptyList()))
        assertTrue(wrong, "may be wrong" in wrong && "mango-4471" in wrong)
        assertEquals("It is mango-4471.", turn("guest wifi password?", "question", ModelReply("It is mango-4471.", emptyList())))
    }

    @Test fun `a change that waits is not called done`() {
        notes.seed("Dentist", "Tuesday")
        val delete = call("delete_note", "note_id" to 1)
        assertEquals("Please confirm or cancel the change below.", turn("cancel the dentist", "delete", delete, ModelReply("The dentist appointment has been cancelled.", emptyList())))
        assertEquals("The app is asking for confirmation to cancel it.", turn("cancel the dentist", "delete", delete, ModelReply("The app is asking for confirmation to cancel it.", emptyList())))
    }

    @Test fun `it stops after three refusals`() {
        val bad = call("append_to_note", "note_id" to 99, "text" to "milk")
        turn("milk", "save", bad, bad, bad)
        assertEquals("milk", notes.all().single().body)
    }

    @Test fun `numbers are compared without leading zeros`() {
        assertEquals(emptyList<String>(), Numbers.unknown("at 5:00", listOf("5 00")))
        assertEquals(listOf("8"), Numbers.unknown("on 8 December", listOf("on 28 December")))
        assertNull(Numbers.original("something else 7", listOf("the plumber is 5")))
    }
}
