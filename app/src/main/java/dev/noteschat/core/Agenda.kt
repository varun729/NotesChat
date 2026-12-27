package dev.noteschat.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** An entry of the phone's calendar. [own] entries are in the calendar of this app, the only one it writes to. */
data class Entry(
    val id: Long,
    val title: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    val allDay: Boolean = false,
    val place: String = "",
    val calendar: String = NAME,
    val own: Boolean = true,
    val repeats: Boolean = false,
    /** Alerts at its time and does not count as busy. */
    val reminder: Boolean = false,
    val alertMinutes: Int? = null,
) {
    /** Whether this is still what the user was shown. */
    fun sameAs(other: Entry) = title == other.title && start == other.start && end == other.end && allDay == other.allDay

    /** For the user, such as "Tue 29 Dec 2026, 4:00 pm". */
    val whenText: String get() = start.format(DAY) + if (allDay) "" else ", " + start.format(CLOCK).lowercase()

    /** For the model. */
    val forModel: String get() = "[event $id] ${start.format(MODEL_DAY)} " +
        (if (allDay) "all day" else "${start.toLocalTime()}-${end.toLocalTime()}") + " $title" +
        listOfNotNull(
            place.takeIf { it.isNotBlank() }?.let { "at $it" },
            "repeats".takeIf { repeats },
            "read only, in calendar $calendar".takeIf { !own },
        ).joinToString("; ").let { if (it.isEmpty()) "" else " ($it)" }

    companion object {
        const val NAME = "Notes Chat"
        const val DONE = "✓ "
        private val DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
        private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
        val MODEL_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE yyyy-MM-dd", Locale.ENGLISH)
    }
}

/** What the model may use without the user confirming: look, and add. */
interface AddOnlyAgenda {
    /** Everything in the calendars that the user has switched on, in order. */
    fun between(from: LocalDateTime, to: LocalDateTime): List<Entry>
    fun get(id: Long): Entry?

    /** Adds to the calendar of this app. Null if that did not work. */
    fun add(entry: Entry): Entry?

    /** Removes an entry that [add] has just returned, because its note could not be saved. */
    fun takeBack(entry: Entry)
}

/** Call only after the user confirmed. Each returns false, and does nothing, if the entry is not as expected any more. */
interface EditableAgenda : AddOnlyAgenda {
    fun change(before: Entry, after: Entry): Boolean
    fun remove(before: Entry): Boolean
}

/** Which line of a note belongs to a calendar entry. The title and time find the entry again if its number changes. */
data class EventLink(val event: Long, val note: Long, val line: String, val title: String, val start: LocalDateTime)

interface EventLinks {
    fun all(): List<EventLink>
    fun put(link: EventLink)
    fun remove(event: Long)
}

/** A line in a note that has a calendar entry ends with its time, as in "Dentist (Tue 29 Dec 2026, 4:00 pm, calendar entry created)". */
object EventLine {
    private const val CREATED = "calendar entry created"
    private const val GONE = "no longer in the calendar"
    private val ending = Regex(" ?\\(([^()]*), ($CREATED|$GONE)\\)")

    fun of(words: String, entry: Entry): String = "${words(words)} (${entry.whenText}, $CREATED)"

    fun words(line: String): String = ending.replace(line, "").trim()

    fun hasEntry(line: String): Boolean = ", $CREATED)" in line

    fun withoutEntry(line: String): String = line.replace(", $CREATED)", ", $GONE)")

    /** The line of [link], also after its note was joined with another. Null if the user has changed it. */
    fun find(link: EventLink, notes: AppendOnlyNotes): Pair<Note, LineRef>? =
        (listOfNotNull(notes.get(link.note)).asSequence() + notes.all().asSequence()).firstNotNullOfOrNull { note ->
            note.lines.indexOf(link.line).takeIf { it >= 0 }?.let { note to LineRef(it + 1, link.line) }
        }
}

/** Notes whose calendar entry was changed or deleted in a calendar app. The user decides whether the note follows. */
object Drift {
    private const val MOST = 3

    fun find(agenda: AddOnlyAgenda, links: EventLinks, notes: AppendOnlyNotes, now: LocalDateTime, pending: List<Change>): List<Pair<Change.ReplaceLine, String>> {
        val found = mutableListOf<Pair<Change.ReplaceLine, String>>()
        for (link in links.all().filter { it.start > now.minusDays(1) }) {
            if (found.size == MOST) break
            val place = EventLine.find(link, notes)
            if (place == null) {
                links.remove(link.event) // The user has rewritten the line, so it goes its own way.
                continue
            }
            val (note, line) = place
            var entry = agenda.get(link.event)
            if (entry == null) {
                entry = agenda.between(link.start, link.start.plusMinutes(1)).find { it.own && it.title == link.title && it.start == link.start }
                if (entry != null) {
                    links.remove(link.event)
                    links.put(link.copy(event = entry.id))
                }
            }
            val new = if (entry == null) EventLine.withoutEntry(line.text) else EventLine.of(line.text, entry)
            if (new == line.text) continue
            val change = Change.ReplaceLine(note.id, note.title, line, new)
            if (change !in pending) found += change to if (entry == null) "This entry is no longer in the calendar." else "The calendar has another time for this."
        }
        return found
    }
}

/**
 * Small models get dates wrong now and then. This compares a date with the user's own words, but only when
 * they name a single day, so that there is no doubt which one is meant.
 */
object DateCheck {
    private val relative = listOf(
        Regex("(?i)\\bday after tomorrow\\b|\\bparso[n]?\\b|परसों") to 2L,
        Regex("(?i)\\btomorrow\\b|\\bkal\\b|कल") to 1L,
        Regex("(?i)\\btoday\\b|\\btonight\\b|\\baaj\\b|आज") to 0L,
    )
    private val weekdays = mapOf(
        DayOfWeek.MONDAY to "monday|som[vw]aa?r|सोमवार", DayOfWeek.TUESDAY to "tuesday|mangal[vw]aa?r|मंगलवार",
        DayOfWeek.WEDNESDAY to "wednesday|budh[vw]aa?r|बुधवार", DayOfWeek.THURSDAY to "thursday|guru[vw]aa?r|गुरुवार",
        DayOfWeek.FRIDAY to "friday|shukra?[vw]aa?r|शुक्रवार", DayOfWeek.SATURDAY to "saturday|shani[vw]aa?r|शनिवार",
        DayOfWeek.SUNDAY to "sunday|ravi[vw]aa?r|itwaa?r|रविवार|इतवार",
    ).mapValues { Regex("(?i)(?<![\\p{L}])(${it.value})(?![\\p{L}\\p{M}])") }
    private const val MONTHS = "jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec"
    private val dayMonth = Regex("(?i)\\b(\\d{1,2})(?:st|nd|rd|th)? (?:of )?($MONTHS)[a-z]*\\b")
    private val monthDay = Regex("(?i)\\b($MONTHS)[a-z]* (\\d{1,2})(?:st|nd|rd|th)?\\b(?!:)")
    private val repeating = Regex("(?i)\\b(every|each|daily|weekly|monthly|har|roz|rozana)\\b|हर |रोज़|रोज")
    private val early = Regex("(?i)\\d ?a\\.?m\\b|\\b(morning|night|midnight|early|subah|raat|tadke|savere)\\b|सुबह|रात")

    fun repeats(message: String) = repeating.containsMatchIn(message)

    fun parseDate(text: String): LocalDate? = try {
        LocalDate.parse(text.trim().take(10))
    } catch (_: DateTimeParseException) {
        null
    }

    fun parseTime(text: String): LocalTime? = try {
        LocalTime.parse(text.trim().substringAfter('T').let { if (it.indexOf(':') == 1) "0$it" else it }.take(5))
    } catch (_: DateTimeParseException) {
        null
    }

    /** "At 4" means the afternoon unless the user says otherwise. */
    fun daytime(time: LocalTime, message: String): LocalTime =
        if (time.hour in 1..5 && !early.containsMatchIn(message)) time.plusHours(12) else time

    fun mayBeEvening(message: String) = !early.containsMatchIn(message)

    /** What is wrong with [date], for the model, or null. */
    fun problem(date: LocalDate, message: String, today: LocalDate): String? {
        var rest = message
        val named = mutableListOf<Pair<String, (LocalDate) -> Boolean>>()
        for ((words, days) in relative) {
            words.findAll(rest).forEach { m -> named += "\"${m.value}\", which is ${today.plusDays(days)}" to { it == today.plusDays(days) } }
            rest = words.replace(rest, " ")
        }
        for ((day, words) in weekdays) words.findAll(rest).forEach { m -> named += "\"${m.value}\"" to { it.dayOfWeek == day } }
        fun onDay(day: String, month: String, shown: String) {
            val m = Month.entries.first { it.name.startsWith(month.take(3).uppercase()) }
            named += "\"$shown\"" to { it.month == m && it.dayOfMonth == day.toInt() }
        }
        dayMonth.findAll(rest).forEach { onDay(it.groupValues[1], it.groupValues[2], it.value) }
        monthDay.findAll(dayMonth.replace(rest, " ")).forEach { onDay(it.groupValues[2], it.groupValues[1], it.value) }
        // "Tuesday 29 December" names one day twice, so both have to fit. Two different days can't be told apart.
        if (named.size !in 1..2 || (0L..400L).none { days -> named.all { it.second(today.plusDays(days)) } }) return null
        return named.firstOrNull { !it.second(date) }
            ?.let { "$date is a ${date.dayOfWeek.name.lowercase().replaceFirstChar(Char::uppercase)}, but the user said ${it.first}. Work the date out again" }
    }

    /** Whether the text names a day at all. */
    fun namesDay(text: String) = relative.any { it.first.containsMatchIn(text) } || weekdays.values.any { it.containsMatchIn(text) } ||
        dayMonth.containsMatchIn(text) || monthDay.containsMatchIn(text)

    private val clock = Regex("(?i)\\b\\d{1,2}([:.]\\d{2})? ?([ap]\\.?m\\b|baje|o'?clock)|\\b\\d{1,2}:\\d{2}\\b|\\b(at|by) \\d{1,2}\\b(?![.,]?\\d)|\\d ?बजे")
    private val reminding = Regex("(?i)\\b(remind\\w*|yaad|forget|bhool\\w*|bhul\\w*|due|deadline|last date|alarm|alert)\\b|याद|भूल")

    fun namesTime(text: String) = clock.containsMatchIn(text)

    /** Whether the user wants to be told at that time, rather than before it. */
    fun asksReminder(message: String) = reminding.containsMatchIn(message)

    /** The next two weeks, so that the model can look a weekday up instead of calculating it. */
    fun table(today: LocalDate): String =
        "Dates: today is ${today.format(Entry.MODEL_DAY)}. " + (1L..13L).joinToString(", ") { today.plusDays(it).format(Entry.MODEL_DAY) } + "."
}
