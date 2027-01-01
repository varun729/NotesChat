package dev.noteschat.core

import java.time.DayOfWeek
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmFormTest {
    /** A Sunday evening. */
    private val now = LocalDateTime.of(2026, 12, 27, 21, 50, 40)
    private val set = "What does the user want" to "set"

    private fun read(message: String, vararg answers: Pair<String, String>, at: LocalDateTime = now) =
        runBlocking { AlarmForm(FakeAsker(*answers, "also want" to "no", "alarm for" to "nothing")).read(message, at) { "a" } }

    private fun time(hour: String, half: String, day: String? = null) = listOfNotNull(
        "say a day" to if (day == null) "no" else "yes", day?.let { "Which day does" to it }, "hour" to hour, "are the minutes" to "00", "am or pm" to half,
    ).toTypedArray()

    @Test fun `it recognises alarms in English and Hinglish`() {
        for (m in listOf("set an alarm for 6 am", "wake me at 5:30", "subah 6 baje jaga dena", "kal 6 baje utha do", "अलार्म लगा दो", "mujhe 5 baje uthana")) assertTrue(m, AlarmForm.mayBe(m))
        for (m in listOf("dentist at 6", "remind me at 6 to call Ravi", "buy milk", "what's on tomorrow?")) assertFalse(m, AlarmForm.mayBe(m))
    }

    @Test fun `an alarm waits for the user, for the next time the clock shows that hour`() {
        val answer = read("set an alarm for 6 am", set, *time("6", "am"))!!
        assertEquals(Card.Alarm("a", LocalDateTime.of(2026, 12, 28, 6, 0), emptyList(), "Morning alarm"), answer.card)
        assertEquals("6:00 am tomorrow, Monday 28 December", AlarmForm.describe(answer.card!!, now.toLocalDate()))
        assertEquals(LocalDateTime.of(2026, 12, 27, 23, 0), read("alarm at 11 pm", set, *time("11", "pm"))!!.card!!.at)
    }

    @Test fun `the name comes from the message, or from the time`() {
        assertEquals("flight", runBlocking { AlarmForm(FakeAsker(set, *time("4", "am"), "also want" to "no", "alarm for" to "Flight.")).read("alarm at 4 am for my flight", now) { "a" } }!!.card!!.label.lowercase())
        fun name(message: String, said: String, hour: String = "6", half: String = "am") =
            runBlocking { AlarmForm(FakeAsker(set, *time(hour, half), "also want" to "no", "alarm for" to said)).read(message, now) { "a" } }!!.card!!.label
        assertEquals("Morning alarm", name("alarm at 6 am", "gym class")) // Not in the message.
        assertEquals("Gym", name("wake me up for the gym at 6", "wake up for the gym"))
        assertEquals("Flight", name("mujhe 6 baje uthana, flight hai", "flight hai"))
        assertEquals("Wake up", name("wake me at 6", "nothing"))
        assertEquals("Afternoon alarm", name("alarm at 2 pm", "nothing", "2", "pm"))
        assertEquals("Night alarm", name("alarm at 11 pm", "nothing", "11", "pm"))
    }

    @Test fun `what the clock can't do is said, not done wrongly`() {
        val far = read("alarm on Wednesday at 6 am", set, *time("6", "am", "Wednesday"))!!
        assertNull(far.card)
        assertTrue(far.text, "24 hours" in far.text && "Wednesday 30 December at 6:00 am" in far.text)
        // Tomorrow at 11 pm is more than 24 hours away: the clock would ring tonight.
        assertNull(read("alarm tomorrow at 11 pm", set, *time("11", "pm", "tomorrow"))!!.card)
        assertTrue("has passed" in read("alarm today at 5 pm", set, *time("5", "pm", "today"))!!.text)
        assertTrue("Clock app" in read("cancel my 6 am alarm", "What does the user want" to "cancel")!!.text)
        assertTrue("does not let me see" in read("is my alarm on?", "What does the user want" to "ask")!!.text)
        assertNull(read("the fire alarm needs a battery", "What does the user want" to "other"))
    }

    @Test fun `a time is not a name, and changing is not setting`() {
        for ((message, label) in listOf("alarm at 6 am" to "6 am", "subah 6 baje jaga dena" to "subah", "alarm for noon tomorrow" to "noon tomorrow", "wake me at 6" to "wake me"))
            assertEquals(message, if ("wake" in message || "jaga" in message) "Wake up" else "Morning alarm", runBlocking { AlarmForm(FakeAsker(set, *time("6", "am"), "also want" to "no", "alarm for" to label)).read(message, now) { "a" } }!!.card!!.label)
        for (m in listOf("change the alarm to 7", "alarm band kar do", "turn off my 6 am alarm")) assertNull(m, read(m, set, *time("7", "am"))!!.card)
    }

    @Test fun `without a time it asks`() = assertTrue(read("wake me up tomorrow", set, "say a time" to "no", "say a day" to "yes", "Which day does" to "tomorrow")!!.text == AlarmForm.ASK_TIME)

    @Test fun `repeating alarms`() {
        fun days(message: String, often: String) = read(message, set, "How often" to often, *time("6", "am"))!!.card!!
        assertEquals(DayOfWeek.entries, days("alarm every day at 6 am", "every day").days)
        assertEquals(listOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), days("alarm every Mon and Fri at 6 am", "every day").days)
        assertEquals("6:00 am every Monday and Friday", AlarmForm.describe(days("alarm every Mon and Fri at 6 am", "every day"), now.toLocalDate()))
        // From a log: this was taken for one alarm on Sunday.
        val several = listOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        val recurring = days("set an alarm for 6:30am on Sunday, Tuesday, Thursday, and Saturday mornings. This is a recurring alarm that never ends.", "certain days")
        assertEquals(several, recurring.days)
        assertEquals(listOf(DayOfWeek.SUNDAY), days("recurring alarm on Sunday at 6 am", "certain days").days)
        assertEquals(DayOfWeek.entries - DayOfWeek.SUNDAY, days("alarm every day at 6 am, not on Sunday", "every day").days)
        fun named(message: String, each: String) = read(message, set, "each of these days" to each, "How often" to "certain days", *time("6", "am"), "say a day" to "yes", "Which day" to "Monday")!!
        assertEquals(listOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), named("alarm at 6 am on Tuesday and Thursday", "yes").card!!.days)
        assertTrue(named("alarm at 6 am on Monday, I fly on Tuesday", "no").card?.days.orEmpty().isEmpty())
        val work = days("alarm at 6 am on weekdays", "weekends")
        assertEquals("6:00 am Monday to Friday", AlarmForm.describe(work, now.toLocalDate()))
        assertEquals(LocalDateTime.of(2026, 12, 28, 6, 0), work.at)
        assertEquals(listOf(DayOfWeek.TUESDAY), days("har mangalwar 6 baje alarm", "certain days").days)
        // The model must not make an alarm repeat by itself.
        assertTrue(read("alarm at 6 am", set, "How often" to "every day", *time("6", "am"))!!.card!!.days.isEmpty())
    }

    @Test fun `in so many minutes, without the model`() {
        assertEquals(LocalDateTime.of(2026, 12, 27, 22, 11), read("alarm in 20 minutes", set)!!.card!!.at)
        assertEquals(LocalDateTime.of(2026, 12, 27, 23, 51), read("2 ghante baad utha dena", set)!!.card!!.at)
        assertEquals(LocalDateTime.of(2026, 12, 27, 22, 51), read("wake me in an hour", set)!!.card!!.at)
    }

    @Test fun `a late answer sets nothing`() {
        val card = Card.Alarm("a", LocalDateTime.of(2026, 12, 28, 6, 0), emptyList(), "")
        assertTrue(AlarmForm.stillRight(card, now))
        assertFalse(AlarmForm.stillRight(card, LocalDateTime.of(2026, 12, 28, 6, 1)))
        assertTrue(AlarmForm.stillRight(card.copy(days = DayOfWeek.entries), LocalDateTime.of(2027, 1, 5, 6, 1)))
    }
}
