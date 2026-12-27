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

    /** When it ends, if that is worth saying, such as "5:30 pm". */
    val endText: String? get() = if (allDay || reminder) null else
        end.format(CLOCK).lowercase() + if (java.time.Duration.between(start, end) >= java.time.Duration.ofDays(1)) " on ${end.format(DAY)}" else ""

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
        /** A time as a moment, so that it still means the same after the phone's time zone changes. A whole day has no zone. */
        fun store(time: LocalDateTime, day: Boolean): String =
            if (day) "$time" else "${time.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()}"

        fun restore(text: String): LocalDateTime =
            if ('T' in text) LocalDateTime.parse(text)
            else LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(text.toLong()), java.time.ZoneId.systemDefault())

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
data class EventLink(val event: Long, val note: Long, val line: String, val title: String, val start: LocalDateTime, val allDay: Boolean = false)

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
                // The user has rewritten the line, so it goes its own way. If the whole note is missing, it may come back.
                if (notes.get(link.note) != null) links.remove(link.event)
                continue
            }
            val (note, line) = place
            var entry = agenda.get(link.event)?.takeIf { it.own }
            if (entry == null) {
                entry = agenda.between(link.start, link.start.plusMinutes(1)).find { it.own && it.title == link.title && it.start == link.start }
                if (entry != null) {
                    links.remove(link.event)
                    links.put(link.copy(event = entry.id))
                }
            }
            // Compared by time, not by text: after a change of time zone the text differs, but nothing has moved.
            if (entry != null && (entry.start == link.start || entry.repeats)) continue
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
    // Kotlin's \b does not know Hindi letters, so "दोपहर" would contain "हर" and "निकलना" would contain "कल".
    private const val FROM = "(?<![\\p{L}\\p{M}\\d])"
    private const val TO = "(?![\\p{L}\\p{M}])"
    private fun words(any: String) = Regex("(?i)$FROM(?:$any)$TO")

    private val relative = listOf(
        words("day after tomorrow|parson?|परसों") to 2L,
        words("tomorrow|kal|कल") to 1L,
        words("today|tonight|aaj|आज") to 0L,
    )
    private const val HINDI_DAYS = "(?:som|mangal|budh|guru|shukra?|shani|ravi)[vw]aa?r|itwaa?r|(?:सोम|मंगल|बुध|गुरु|शुक्र|शनि|रवि)वार|इतवार"
    private const val DAYS = "(?:mon|tues|wednes|thurs|fri|satur|sun)day|$HINDI_DAYS"
    private val weekdays = mapOf(
        DayOfWeek.MONDAY to "monday|som[vw]aa?r|सोमवार", DayOfWeek.TUESDAY to "tuesday|mangal[vw]aa?r|मंगलवार",
        DayOfWeek.WEDNESDAY to "wednesday|budh[vw]aa?r|बुधवार", DayOfWeek.THURSDAY to "thursday|guru[vw]aa?r|गुरुवार",
        DayOfWeek.FRIDAY to "friday|shukra?[vw]aa?r|शुक्रवार", DayOfWeek.SATURDAY to "saturday|shani[vw]aa?r|शनिवार",
        DayOfWeek.SUNDAY to "sunday|ravi[vw]aa?r|itwaa?r|रविवार|इतवार",
    ).mapValues { words(it.value) }
    private const val MONTHS = "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"
    private const val NOT_A_TIME = "(?! ?(?:[ap]\\.?m\\b|baje|o'?clock|बजे|[:.]\\d))"
    private val dayMonth = Regex("(?i)$FROM(\\d{1,2})(?:st|nd|rd|th)? (?:of )?($MONTHS)$TO")
    private val monthDay = Regex("(?i)$FROM($MONTHS)\\.? (\\d{1,2})(?:st|nd|rd|th)?\\b$NOT_A_TIME")
    private const val SHORT_DAYS = "mon|tues?|wed|thu(?:rs?)?|fri|sat|sun"
    private val repeating = Regex(
        "(?i)$FROM(?:daily|everyday|roz|roj|rozana|(?:weekly|monthly|yearly) on|every \\d+(?:st|nd|rd|th)|(?:every|each) (?:$SHORT_DAYS)|" +
            "(?:every|each|har) (?:other |single |alternate |working |few |two |three |four |six |second |third |do |teen |char |\\d+(?:st|nd|rd|th)? )?" +
            "(?:days?|weeks?|months?|years?|hours?|mornings?|evenings?|afternoons?|nights?|weekdays?|weekends?|$DAYS|$MONTHS|" +
            "din|hafte|mahine|saal|subah|shaa?m|raat)|(?:mon|tues|wednes|thurs|fri|satur|sun)days|" +
            "रोज़?|रोज़|(?:हर|प्रति) (?:दिन|हफ्ते|हफ़्ते|महीने|साल|सुबह|शाम|रात|$DAYS))$TO",
    )
    private val written = Regex("(?i)(\\d{1,2})(?:[:.](\\d{2}))?(?::\\d{2}(?:\\.\\d+)?)?(?:Z|[+-]\\d{2}:?\\d{2})? ?([ap]\\.?m\\.?)?")
    private val early = Regex("(?i)\\d ?a\\.?m\\b|${words("morning|night|midnight|early|subah|raat|tadke|savere|सुबह|रात").pattern}")

    /** "A day before", "by two days": then the day itself is not the one that is named. */
    private val offset = words("before|after|later|earlier|within|until|till|pehle|baad|days?|weeks?|din|hafte|पहले|बाद|दिन|हफ्ते")

    private val periodic = words("weekly|monthly|yearly|annual")
    private val morning = Regex("(?i)\\d ?a\\.?m\\b|${words("morning|subah|savere|tadke|सुबह").pattern}")

    /** "Weekly sync Monday at 10" may mean one or all of them. It becomes one entry, and the user is told. */
    fun maybeRepeats(message: String) = periodic.containsMatchIn(message)

    fun namesMorning(message: String) = morning.containsMatchIn(message)

    fun repeats(message: String) = repeating.containsMatchIn(message)

    fun parseDate(text: String): LocalDate? = try {
        LocalDate.parse(text.trim().take(10))
    } catch (_: DateTimeParseException) {
        null
    }

    fun parseTime(text: String): LocalTime? {
        val (hour, minute, half) = written.matchEntire(text.trim().substringAfter('T'))?.destructured ?: return null
        val h = hour.toInt()
        return try {
            LocalTime.of(if (half.isEmpty()) h else h % 12 + (if (half.startsWith("p", ignoreCase = true)) 12 else 0), minute.ifEmpty { "0" }.toInt())
        } catch (_: java.time.DateTimeException) {
            null
        }
    }

    /** "At 4" means the afternoon unless the user says otherwise. */
    fun daytime(time: LocalTime, message: String): LocalTime =
        if (time.hour in 1..5 && !early.containsMatchIn(message)) time.plusHours(12) else time

    fun mayBeEvening(message: String) = !early.containsMatchIn(message)

    private class Named(val at: IntRange, val shown: String, val fits: (LocalDate) -> Boolean)

    /** The words for the one day that the message names. Empty if there is none, or if it could be another day. */
    private fun named(message: String, today: LocalDate): List<Named> {
        var rest = message
        val named = mutableListOf<Named>()
        fun take(words: Regex, name: (MatchResult) -> Named) {
            words.findAll(rest).forEach { named += name(it) }
            rest = words.replace(rest) { " ".repeat(it.value.length) }
        }
        for ((words, days) in relative) take(words) { m ->
            Named(m.range, "\"${m.value}\", which is ${today.plusDays(days)}") { it == today.plusDays(days) }
        }
        if (offset.containsMatchIn(rest)) return emptyList()
        for ((day, words) in weekdays) take(words) { m -> Named(m.range, "\"${m.value}\"") { it.dayOfWeek == day } }
        fun onDay(m: MatchResult, day: String, month: String): Named {
            val name = Month.entries.first { it.name.startsWith(month.take(3).uppercase()) }
            return Named(m.range, "\"${m.value}\"") { it.month == name && it.dayOfMonth == day.toInt() }
        }
        take(dayMonth) { onDay(it, it.groupValues[1], it.groupValues[2]) }
        take(monthDay) { onDay(it, it.groupValues[2], it.groupValues[1]) }
        named.sortBy { it.at.first }
        // "Tuesday, 29 December" names one day twice, so both have to fit. Two different days can't be told apart.
        val one = named.size == 1 || named.size == 2 &&
            message.substring(named[0].at.last + 1, named[1].at.first).matches(Regex("(?i)[\\s,(]*(?:the |on |ko )?"))
        return named.takeIf { one && (0L..400L).any { days -> named.all { it.fits(today.plusDays(days)) } } }.orEmpty()
    }

    /** What is wrong with [date], for the model, or null. */
    fun problem(date: LocalDate, message: String, today: LocalDate): String? =
        named(message, today).firstOrNull { !it.fits(date) }
            ?.let { "$date is a ${date.dayOfWeek.name.lowercase().replaceFirstChar(Char::uppercase)}, but the user said ${it.shown}. Work the date out again. If it is right, call the tool again with the same date" }

    /** The day that the message names, if there is no doubt about it. */
    fun day(message: String, today: LocalDate): LocalDate? {
        if (year.containsMatchIn(message)) return null
        val named = named(message, today).ifEmpty { return null }
        // On a Sunday, "on Sunday" is not today.
        val first = if (named.size == 1 && weekdays.values.any { it.containsMatchIn(message) }) 1L else 0L
        return (first..400L).map(today::plusDays).firstOrNull { day -> named.all { it.fits(day) } }
    }

    fun namesWeekday(text: String) = weekdays.values.any { it.containsMatchIn(text) }

    /** The weekdays in the text, also short ones. Only for text that is known to name days, because "sun" is a word too. */
    fun weekdaysIn(text: String): List<DayOfWeek> = DayOfWeek.entries.filter { day ->
        weekdays.getValue(day).containsMatchIn(text) || Regex("(?i)\\b${day.name.take(3)}(${day.name.drop(3)}|s|${day.name.drop(3).take(1)}|${day.name.drop(3).take(2)})?s?\\b").containsMatchIn(text)
    }

    /** Whether the time says which half of the day it is in, as "5 pm" and "17:00" do. */
    fun namesHalf(message: String) = half.containsMatchIn(message)

    private val half = Regex("(?i)\\d ?[ap]\\.?m\\b|\\b(1[3-9]|2[0-3]|0\\d):\\d{2}\\b")

    /** The time that the message names, if it names one only, as HH:MM. */
    fun clockTime(message: String): String? {
        val at = clock.findAll(message).toList().singleOrNull()?.range?.first ?: return null
        val (hour, minute, half) = clockParts.find(message, at)?.destructured ?: return null
        val evening = half.isEmpty() && hour.toInt() in 6..11 && late.containsMatchIn(message)
        return parseTime("$hour:${minute.ifEmpty { "00" }}" + if (half.isNotEmpty()) " ${half.take(1)}m" else if (evening) " pm" else "")?.toString()
    }

    private val year = Regex("\\b20\\d\\d\\b")
    private val clockParts = Regex("(?i)(\\d{1,2})(?:[:.](\\d{2}))?(?: ?([ap]\\.?m)\\b)?")
    private val late = words("evening|night|tonight|shaa?m|raat|शाम|रात")

    /** Whether the text names a day at all. */
    fun namesDay(text: String) = relative.any { it.first.containsMatchIn(text) } || weekdays.values.any { it.containsMatchIn(text) } ||
        dayMonth.containsMatchIn(text) || monthDay.containsMatchIn(text)

    private val clock = Regex("(?i)\\b\\d{1,2}([:.]\\d{2})? ?([ap]\\.?m\\b|baje|o'?clock)|\\b\\d{1,2}:\\d{2}\\b|\\b(at|by) \\d{1,2}\\b(?![.,:]?\\d)|\\d ?बजे")
    private val reminding = Regex("(?i)\\b(remind\\w*|yaad|forget|bhool\\w*|bhul\\w*|due|deadline|last date|alarm|alert)\\b|याद|भूल")

    fun namesTime(text: String) = clock.containsMatchIn(text)

    /** Whether the user wants to be told at that time, rather than before it. */
    fun asksReminder(message: String) = reminding.containsMatchIn(message)

    /** The next two weeks, so that the model can look a weekday up instead of calculating it. */
    fun table(today: LocalDate): String =
        "Dates: today is ${today.format(Entry.MODEL_DAY)}. " + (1L..13L).joinToString(", ") { today.plusDays(it).format(Entry.MODEL_DAY) } + "."
}
