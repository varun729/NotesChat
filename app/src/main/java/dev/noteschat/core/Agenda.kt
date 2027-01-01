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
    /** How it comes back. An entry that [repeats] without one has a rule that this app does not know. */
    val rule: Repeat? = null,
) {
    /** Whether this is still what the user was shown. */
    fun sameAs(other: Entry) = title == other.title && start == other.start && end == other.end && allDay == other.allDay &&
        (rule?.sameAs(other.rule) ?: (other.rule == null))

    /** One day of a series, or a series with an unknown rule, is left to the calendar app. */
    val removable get() = own && (!repeats || rule != null)

    /** When it ends, if that is worth saying, such as "5:30 pm". */
    val endText: String? get() = if (allDay || reminder) null else
        end.format(CLOCK).lowercase() + if (java.time.Duration.between(start, end) >= java.time.Duration.ofDays(1)) " on ${end.format(DAY)}" else ""

    /** For the user, such as "Tue 29 Dec 2026, 4:00 pm". */
    val whenText: String get() = rule?.let { it.words(start.toLocalDate()) + (if (allDay) "" else ", " + start.format(CLOCK).lowercase()) + ", from " + start.format(DAY) }
        ?: (start.format(DAY) + if (allDay) "" else ", " + start.format(CLOCK).lowercase())

    /** For the model. */
    val forModel: String get() = "[event $id] ${start.format(MODEL_DAY)} " +
        (if (allDay) "all day" else "${start.toLocalTime()}-${end.toLocalTime()}") + " ${flat(title)}" +
        listOfNotNull(
            place.takeIf { it.isNotBlank() }?.let { "at ${flat(it)}" },
            if (repeats) "repeats" + rule?.let { " ${it.words(start.toLocalDate())}" }.orEmpty() else null,
            "read only, in calendar ${flat(calendar)}".takeIf { !own },
        ).joinToString("; ").let { if (it.isEmpty()) "" else " ($it)" }

    companion object {
        /** Others can write into a calendar. A line break could make their text look like a message of the user. */
        private fun flat(text: String) = text.replace(Regex("\\s+"), " ").trim().take(120)

        /** A time as a moment, so that it still means the same after the phone's time zone changes. A whole day has no zone. */
        fun store(time: LocalDateTime, day: Boolean): String =
            if (day) "$time" else "${time.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()}"

        fun restore(text: String): LocalDateTime =
            if ('T' in text) LocalDateTime.parse(text)
            else LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(text.toLong()), java.time.ZoneId.systemDefault())

        /** How many minutes before its start an entry alerts, or null if it is too late for that. */
        fun alertFor(start: LocalDateTime, allDay: Boolean, reminder: Boolean, now: LocalDateTime): Int? = when {
            // Nine in the morning of the day before, or six in the evening if that is over.
            allDay -> listOf(15 * 60, 6 * 60).find { start.minusMinutes(it.toLong()) > now }
            reminder -> 0
            else -> java.time.Duration.between(now, start).toMinutes().coerceIn(0, 30).toInt()
        }

        const val NAME = "Notes Chat"
        const val DONE = "✓ "
        private val DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
        private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
        val MODEL_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE yyyy-MM-dd", Locale.ENGLISH)
    }
}

/** What the model may use without the user confirming: look, and add. */
interface AddOnlyAgenda {
    /** Whether entries can be added now. Otherwise the user has to open the calendar in the calendar app first. */
    val open: Boolean get() = true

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

/** Finds out whether the user asks for the entries that are still waiting for the calendar. */
object Waiting {
    private val calendar = Regex("(?i)\\b(calend[ae]rs?|entry|entries|events?|reminders?)\\b|कैलेंडर|कैलेण्डर|एंट्री|रिमाइंडर")
    private val add = Regex("(?i)\\b(add|create|make|put|try|retry|schedule|set|save|daa?l|bana|jod|kar ?do|kar ?de)\\b|डाल|बना|जोड़|कर दो|कर दे")
    private val opened = Regex("(?i)\\b(opened|is open|open now|switched (it )?on|khol (di|li)y?a|khul gaya)\\b|खोल दिया|खुल गया")
    private val several = Regex("(?i)\\b(all|both|entries|events|reminders|them|these|those|sab|dono|saare)\\b|सब|दोनों")
    private val plain = ("calendar calender calendars calander entry entries event events reminder reminders add create make put try retry schedule set save dal daal bana jod kar karo do de diya kholdiya khol khul gaya " +
        "please now again earlier before previous last failed missing waiting open opened switched on all both them these those it that this the my to in into for from was not because can you could app notes chat note " +
        "mein me main ab abhi phir se wala wali pehle sab dono saare ko ka ki ke yes ok okay haan hai is now").split(" ").toSet()

    /** Null if the message is about something else, and then the model answers it. */
    fun asked(message: String, waiting: List<Card.Unscheduled>): List<Card.Unscheduled>? {
        if (waiting.isEmpty() || message.length > 120 || !calendar.containsMatchIn(message) || !(add.containsMatchIn(message) || opened.containsMatchIn(message))) return null
        // With a day or time of its own, it is about something new.
        if (DateCheck.namesDay(message) || DateCheck.namesTime(message)) return null
        val words = NoteSearch.tokens(message).filter { it !in plain }
        if (words.isEmpty()) return if (several.containsMatchIn(message) || opened.containsMatchIn(message)) waiting else waiting.takeLast(1)
        return waiting.filter { card -> NoteSearch.tokens("${card.entry.title} ${card.words}").any { it in words } }.ifEmpty { null }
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
    private const val HINDI_DAYS = "(?:som|mangal|budh|guru|veer|brihaspati|bruhaspati|shukra?|shani|ravi)[vw]aa?r|[ie]twaa?r|" +
        "(?:सोम|मंगल|बुध|गुरु|गुरू|वीर|बृहस्पति|शुक्र|शनि|रवि)वार|इतवार|एतवार"
    private const val DAYS = "(?:mon|tues|wednes|thurs|fri|satur|sun)day|$HINDI_DAYS"
    // "Sat" and "sun" are words too, so they need something around them that belongs to a day.
    private const val DAY_BEFORE = "(?<=\\bon |\\bnext |\\bthis |\\bby |\\bcoming )"
    private const val DAY_AFTER = "(?= (?:at|morning|evening|afternoon|night|noon|\\d))"
    private fun short(day: String) = "$DAY_BEFORE$day|(?<!\\bthe )$day$DAY_AFTER"
    private val weekdays = mapOf(
        DayOfWeek.MONDAY to "monday|mon|som[vw]aa?r|सोमवार", DayOfWeek.TUESDAY to "tuesday|tues?|mangal[vw]aa?r|मंगलवार",
        DayOfWeek.WEDNESDAY to "wednesday|wed|budh[vw]aa?r|बुधवार",
        DayOfWeek.THURSDAY to "thursday|thu(?:rs?)?|(?:guru|veer|brihaspati|bruhaspati)[vw]aa?r|गुरुवार|गुरूवार|वीरवार|बृहस्पतिवार",
        DayOfWeek.FRIDAY to "friday|fri|shukra?[vw]aa?r|शुक्रवार", DayOfWeek.SATURDAY to "saturday|${short("sat")}|shani[vw]aa?r|शनिवार",
        DayOfWeek.SUNDAY to "sunday|${short("sun")}|ravi[vw]aa?r|[ie]twaa?r|रविवार|इतवार|एतवार",
    ).mapValues { words(it.value) }
    private const val MONTHS = "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?|" +
        "janvari|farvari|sitambar|aktu[bv]ar|navambar|disambar|जनवरी|फरवरी|फ़रवरी|मार्च|अप्रैल|मई|जून|जुलाई|अगस्त|सितंबर|सितम्बर|अक्टूबर|अक्तूबर|नवंबर|नवम्बर|दिसंबर|दिसम्बर"
    private val hindiMonths = listOf(
        "janvari जनवरी", "farvari फरवरी फ़रवरी", "मार्च", "अप्रैल", "मई", "जून", "जुलाई", "अगस्त", "sitambar सितंबर सितम्बर", "aktubar aktuvar अक्टूबर अक्तूबर", "navambar नवंबर नवम्बर", "disambar दिसंबर दिसम्बर",
    ).flatMapIndexed { i, names -> names.split(" ").map { it to Month.of(i + 1) } }.toMap()

    private fun month(name: String): Month = hindiMonths[name.lowercase()] ?: Month.entries.first { it.name.startsWith(name.take(3).uppercase()) }
    private const val NOT_A_TIME = "(?! ?(?:[ap]\\.?m\\b|baje|o'?clock|बजे|[:.]\\d))"
    private val dayMonth = Regex("(?i)$FROM(\\d{1,2})(?:st|nd|rd|th)? (?:of )?($MONTHS)$TO")
    private val monthDay = Regex("(?i)$FROM($MONTHS)\\.? (\\d{1,2})(?:st|nd|rd|th)?\\b$NOT_A_TIME")
    private const val SHORT_DAYS = "mon|tues?|wed|thu(?:rs?)?|fri|sat|sun"
    private val repeating = Regex(
        "(?i)$FROM(?:recurring|repeating|daily(?! needs)|everyday|roz(?! se)|roj(?! se)|rozana|alternate days|(?:once|twice|thrice|\\d times) (?:a|every) (?:day|week|month)|(?:weekly|monthly|yearly) on|every \\d+(?:st|nd|rd|th)|(?:every|each) (?:$SHORT_DAYS)|" +
            "(?:every|each|har) (?:other |single |alternate |working |few |two |three |four |six |second |third |do |teen |char |\\d+(?:st|nd|rd|th)? )?" +
            "(?:days?|weeks?|months?|years?|hours?|mornings?|evenings?|afternoons?|nights?|weekdays?|weekends?|$DAYS|$MONTHS|" +
            "din|hafte|mahine|saal|subah|shaa?m|raat)|(?:mon|tues|wednes|thurs|fri|satur|sun)days|" +
            "रोज़?|रोज़|(?:हर|प्रति) (?:दिन|हफ्ते|हफ़्ते|महीने|साल|सुबह|शाम|रात|$DAYS))$TO",
    )
    private val written = Regex("(?i)(\\d{1,2})(?:[:.](\\d{2}))?(?::\\d{2}(?:\\.\\d+)?)?(?:Z|[+-]\\d{2}:?\\d{2})? ?([ap]\\.?m\\.?)?")
    private val early = Regex("(?i)\\d ?a\\.?m\\b|${words("morning|night|midnight|early|subah|raat|tadke|savere|सुबह|रात").pattern}")

    /** "A day before", "by two days": then the day itself is not the one that is named. */
    private val offset = words("before|after|later|earlier|within|until|till|last|ago|pehle|baad|pichh?l[aei]|days?|weeks?|din|hafte|पहले|बाद|दिन|हफ्ते|पिछले|पिछली")

    /** Something that has happened belongs in the notes only. */
    private val past = words("yesterday|last (?:night|week|month|year|$DAYS)|ago|pichh?l[aei]|पिछले|पिछली")
    fun isPast(text: String) = past.containsMatchIn(text)

    private val periodic = words("weekly|monthly|yearly|annual")
    private val morning = Regex("(?i)\\d ?a\\.?m\\b|${words("morning|subah|savere|tadke|सुबह").pattern}")

    /** "Weekly sync Monday at 10" may mean one or all of them. It becomes one entry, and the user is told. */
    fun maybeRepeats(message: String) = periodic.containsMatchIn(message)

    private val next = words("tomorrow|kal|कल")
    fun saysTomorrow(message: String) = next.containsMatchIn(message)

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
            val name = month(month)
            return Named(m.range, "\"${m.value}\"") { it.month == name && it.dayOfMonth == day.toInt() }
        }
        take(dayMonth) { onDay(it, it.groupValues[1], it.groupValues[2]) }
        take(monthDay) { onDay(it, it.groupValues[2], it.groupValues[1]) }
        named.sortBy { it.at.first }
        // "Tuesday, 29 December" names one day twice, so both have to fit. Two different days can't be told apart.
        val one = named.size == 1 || named.size == 2 &&
            message.substring(named[0].at.last + 1, named[1].at.first).matches(Regex("(?i)[\\s,(]*(?:the |on |ko )?"))
        // "Tuesday 28 December" on a Monday is a mistake, and not meant for the year when it fits.
        return named.takeIf { one && (0L..(if (named.size == 1) 366L else 300L)).any { days -> named.all { it.fits(today.plusDays(days)) } } }.orEmpty()
    }

    private val iso = Regex("\\b20\\d\\d-(\\d\\d)-(\\d\\d)\\b")

    /** The dates in the text, as month and day. */
    fun datesIn(text: String): Set<Pair<Int, Int>> {
        fun number(name: String) = month(name).value
        return (dayMonth.findAll(text).map { number(it.groupValues[2]) to it.groupValues[1].toInt() } +
            monthDay.findAll(text).map { number(it.groupValues[1]) to it.groupValues[2].toInt() } +
            iso.findAll(text).map { it.groupValues[1].toInt() to it.groupValues[2].toInt() }).toSet()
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
        return (first..366L).map(today::plusDays).firstOrNull { day -> named.all { it.fits(day) } }
    }

    private val dayLike = words("(?!to|yester|birth|holi|every|some|any|mid|sports|annual)\\p{L}{2,}day|jumm?[ae]|budh|mangal|guru|shukra?|shani|itvar|\\p{L}{3,}[vw]aa?r|जुमे|जुम्मे")

    /** Whether a word could be a weekday that [weekdays] does not know, such as "jumma" or "thrusday". */
    fun mayNameWeekday(text: String) = dayLike.containsMatchIn(text)

    fun namesWeekday(text: String) = weekdays.values.any { it.containsMatchIn(text) }

    /** The weekdays in the text, also short ones. Only for text that is known to name days, because "sun" is a word too. */
    fun weekdaysIn(text: String): List<DayOfWeek> = DayOfWeek.entries.filter { day ->
        weekdays.getValue(day).containsMatchIn(text) || Regex("(?i)\\b${day.name.take(3)}(${day.name.drop(3)}|s|${day.name.drop(3).take(1)}|${day.name.drop(3).take(2)})?s?\\b").containsMatchIn(text)
    }

    /** Whether the time says which half of the day it is in, as "5 pm" and "17:00" do. */
    fun namesHalf(message: String) = half.containsMatchIn(message)

    private val half = Regex("(?i)\\d ?[ap]\\.?m\\b|\\b(1[3-9]|2[0-3]|0\\d):\\d{2}\\b")

    /** A time in the text, such as "5 pm", "17:30", "at 5" or "5 बजे". */
    private class Clock(val at: IntRange, val hour: Int, val minute: Int, val half: Char?)

    private const val LAST = "$|[,.;!?)](?!\\d)|\\s*$|\\s+(?:to|for|at|on|in|with|and|or|till|until|today|tonight|tomorrow|sharp|every|next|this|kal|aaj|parso|ko|se|tak|ka|ke|ki|please|$DAYS|mon|tues?|wed|thu(?:rs?)?|fri|sat|sun)\\b"
    private val clocks = Regex(
        "(?i)$FROM(\\d{1,2})(?:[:.](\\d{2}))? ?(?:([ap])\\.?m\\b|baje$TO|o'?clock$TO|बजे$TO)|" + // 5 pm, 5:30 baje
            "$FROM(\\d{1,2}):(\\d{2})(?![:\\d])|" + // 17:30
            "\\b(?:at|by|to) (\\d{1,2})(?=$LAST)", // at 5, but not "at 20 rupees" or "by 5 January"
    )
    private const val JOIN = "to|till|until|se|or|ya|and|aur|से|या|और|[-–&]"
    private val joinedBefore = Regex("(?i)\\d(?: ?[ap]\\.?m| ?baje| ?बजे)? ?(?:$JOIN) ?$|\\d $")
    private val joinedAfter = Regex("(?i)^ ?(?:$JOIN) ?\\d")

    private val parts = listOf(
        Regex("(?i)$FROM(?:saa?dhe|साढ़े|साढ़े|साढे) (\\d{1,2})(?= ?(?:baje|बजे|[ap]\\.?m\\b))|\\bhalf past (\\d{1,2})\\b") to 30,
        Regex("(?i)$FROM(?:savaa?|सवा) (\\d{1,2})(?= ?(?:baje|बजे|[ap]\\.?m\\b))|\\bquarter past (\\d{1,2})\\b") to 15,
        Regex("(?i)$FROM(?:paune|पौने) (\\d{1,2})(?= ?(?:baje|बजे|[ap]\\.?m\\b))|\\bquarter to (\\d{1,2})\\b") to -15,
        Regex("(?i)(?<![\\d:.])(\\d{1,2}) ([0-5]\\d)(?= ?[ap]\\.?m\\b)") to 0,
    )

    /** "Sadhe 5 baje" is 5:30, "quarter to 6" is 5:45, and "5 30 pm" is 5:30 pm. */
    private fun inDigits(text: String) = parts.fold(text) { all, (words, add) ->
        words.replace(all) { m ->
            val hour = m.groupValues.drop(1).first { it.isNotEmpty() }.toInt()
            when {
                hour !in 1..12 -> m.value
                add == 0 -> "$hour:${m.groupValues[2]}"
                add < 0 -> "${if (hour == 1) 12 else hour - 1}:45"
                else -> "$hour:$add"
            }
        }
    }

    /** What is left, such as "sadhe paanch", is left to the model. */
    private val fraction = words("saa?dhe|savaa?|paune|quarter|half|साढ़े|साढे|सवा|पौने|past")

    /** In [text] as [inDigits] gives it. */
    private fun clocks(text: String): List<Clock> = clocks.findAll(text).mapNotNull { m ->
        val g = m.groupValues
        val hour = (g[1] + g[4] + g[6]).toInt()
        val minute = (g[2] + g[5]).ifEmpty { "0" }.toInt()
        Clock(m.range, hour, minute, g[3].firstOrNull()?.lowercaseChar()).takeIf { hour in 0..23 && minute in 0..59 && (it.half == null || hour in 1..12) }
    }.toList()

    /** How many times of the day the text names. The two ends of "3 to 5 pm" count as one. */
    fun times(message: String): Int = inDigits(message).let { text -> clocks(text) to text }.let { (all, text) ->
        all.size - all.zipWithNext().count { (a, b) -> Regex("(?i)\\s*(?:to|till|until|se|से|[-–])\\s*").matches(text.substring(a.at.last + 1, b.at.first).ifEmpty { "x" }) }
    }

    /** The time that the message names, if there is only one and no doubt about it, as HH:MM. */
    fun clockTime(said: String): String? {
        val message = inDigits(said)
        if (fraction.containsMatchIn(message)) return null
        val one = clocks(message).singleOrNull() ?: return null
        if (joinedBefore.containsMatchIn(message.substring(0, one.at.first)) || joinedAfter.containsMatchIn(message.substring(one.at.last + 1))) return null
        val night = late.containsMatchIn(message)
        if (one.hour == 12 && one.half == null && night) return null // Midnight, or half past noon?
        val hour = when {
            one.half != null -> one.hour % 12 + if (one.half == 'p') 12 else 0
            one.hour in 6..11 && night -> one.hour + 12
            else -> one.hour
        }
        return LocalTime.of(hour, one.minute).toString()
    }

    /** Numbers that may be an hour: all that are not part of a date. */
    fun hoursIn(message: String): Set<Int> = Regex("\\d{1,2}").findAll(monthDay.replace(dayMonth.replace(inDigits(message), " "), " ")).map { it.value.toInt() }.toSet()

    /**
     * The next moment that fits what was said. "Tonight at 12:30 am" is after midnight, and "at 7" said at ten in the
     * evening is tomorrow. With [date] given, a time that has passed stays in the past, unless the half of the day is open.
     */
    fun moment(date: LocalDate?, time: LocalTime, message: String, now: LocalDateTime): LocalDateTime {
        val today = now.toLocalDate()
        if ((date == null || date == today) && time.hour < 5 && tonight.containsMatchIn(message)) return today.plusDays(1).atTime(time)
        val said = (date ?: today).atTime(time)
        if (said > now || date != null && date != today) return said
        val later = said.plusHours(12)
        if (time.hour < 12 && !namesHalf(message) && !early.containsMatchIn(message) && later > now && later.toLocalDate() == today) return later
        return if (date == null) said.plusDays(1) else said
    }

    private val tonight = words("tonight|aaj raat|आज रात|raat|रात")
    private val year = Regex("\\b20\\d\\d\\b")
    private val late = words("evening|night|tonight|shaa?m|raat|शाम|रात")

    /** Whether the text names a day at all. */
    fun namesDay(text: String) = relative.any { it.first.containsMatchIn(text) } || weekdays.values.any { it.containsMatchIn(text) } ||
        dayMonth.containsMatchIn(text) || monthDay.containsMatchIn(text)

    private val reminding = Regex("(?i)\\b(remind\\w*|yaad|forget|bhool\\w*|bhul\\w*|due|deadline|last date|alarm|alert)\\b|याद|भूल")

    fun namesTime(text: String) = clocks(inDigits(text)).isNotEmpty()

    /** Whether the user wants to be told at that time, rather than before it. */
    fun asksReminder(message: String) = reminding.containsMatchIn(message)

    /** The next two weeks, so that the model can look a weekday up instead of calculating it. */
    fun table(today: LocalDate): String =
        "Dates: today is ${today.format(Entry.MODEL_DAY)}. " + (1L..13L).joinToString(", ") { today.plusDays(it).format(Entry.MODEL_DAY) } + "."
}
