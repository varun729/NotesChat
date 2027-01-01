package dev.noteschat.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** How often a calendar entry comes back. The calendar app gets it as an RRULE. */
data class Repeat(
    val unit: Unit,
    val every: Int = 1,
    /** For weeks. */
    val days: List<DayOfWeek> = emptyList(),
    /** For months. */
    val dayOfMonth: Int? = null,
    /** The last day. Null if it never ends. */
    val until: LocalDate? = null,
) {
    enum class Unit(val freq: String, val word: String) { DAY("DAILY", "day"), WEEK("WEEKLY", "week"), MONTH("MONTHLY", "month"), YEAR("YEARLY", "year") }

    /** For the user, such as "every Tuesday and Thursday". [start] is the first time. */
    fun words(start: LocalDate): String {
        val names = days.ifEmpty { listOf(start.dayOfWeek) }.sorted().map { it.name.lowercase().replaceFirstChar(Char::uppercase) }
        val list = if (names.size > 1) "${names.dropLast(1).joinToString()} and ${names.last()}" else names.joinToString()
        val often = if (every == 1) "every ${unit.word}" else "every $every ${unit.word}s"
        return when (unit) {
            Unit.DAY -> often
            Unit.WEEK -> when {
                every > 1 -> "$often on $list"
                days.size == 7 -> "every day"
                days.sorted() == WORK -> "Monday to Friday"
                else -> "every $list"
            }
            Unit.MONTH -> "$often on the ${ordinal(dayOfMonth ?: start.dayOfMonth)}"
            Unit.YEAR -> "$often on ${start.format(DAY)}"
        } + until?.let { " until ${it.format(LAST)}" }.orEmpty()
    }

    fun fits(day: LocalDate, start: LocalDate): Boolean = when (unit) {
        Unit.DAY -> true
        Unit.WEEK -> day.dayOfWeek in days.ifEmpty { listOf(start.dayOfWeek) }
        Unit.MONTH -> day.dayOfMonth == (dayOfMonth ?: start.dayOfMonth)
        Unit.YEAR -> day.month == start.month && day.dayOfMonth == start.dayOfMonth
    }

    /** The first time from [from] on that is still to come. Null if there is none before the end. */
    fun first(from: LocalDate, time: LocalTime, now: LocalDateTime): LocalDateTime? =
        (0L..1500L).asSequence().map(from::plusDays).filter { fits(it, from) }.map { it.atTime(time) }.firstOrNull { it > now }?.takeIf { until == null || it.toLocalDate() <= until }

    fun rule(allDay: Boolean): String = listOfNotNull(
        "FREQ=${unit.freq}",
        "INTERVAL=$every".takeIf { every > 1 },
        "UNTIL=".takeIf { until != null }?.plus(
            if (allDay) until!!.format(PLAIN) else until!!.atTime(23, 59, 59).atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC).format(MOMENT),
        ),
        days.takeIf { it.isNotEmpty() }?.sorted()?.joinToString(",", "BYDAY=") { it.name.take(2) },
        dayOfMonth?.let { "BYMONTHDAY=$it" },
    ).joinToString(";")

    /** A calendar that syncs may write the same rule in another way. */
    fun sameAs(other: Repeat?) = other != null && unit == other.unit && every == other.every && days.toSet() == other.days.toSet() && dayOfMonth == other.dayOfMonth && (until == null) == (other.until == null)

    /** What the user's words say: a rule, or why there is none. */
    class Asked(val repeat: Repeat?, val from: LocalDate?, val problem: String? = null)

    companion object {
        private val WORK = DayOfWeek.entries.take(5)
        private val DAY = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH)
        private val LAST = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
        private val PLAIN = DateTimeFormatter.ofPattern("yyyyMMdd")
        private val MOMENT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")

        private fun ordinal(n: Int) = "$n" + when { n in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }

        /** Null for a rule that is not one of the above. The app then leaves that entry alone. */
        fun parse(rule: String): Repeat? = runCatching {
            val parts = rule.trim().removePrefix("RRULE:").split(";").filter { it.isNotBlank() }.associate { p -> p.substringBefore("=").uppercase() to p.substringAfter("=") }
            if ((parts.keys - setOf("FREQ", "INTERVAL", "UNTIL", "BYDAY", "BYMONTHDAY", "WKST")).isNotEmpty()) return null
            val unit = Unit.entries.find { it.freq == parts["FREQ"] } ?: return null
            val until = parts["UNTIL"]?.let {
                if ('T' !in it) LocalDate.parse(it, PLAIN) else LocalDateTime.parse(it, MOMENT).toInstant(ZoneOffset.UTC).let { at: Instant -> at.atZone(ZoneId.systemDefault()).toLocalDate() }
            }
            val days = parts["BYDAY"]?.split(",")?.map { d -> DayOfWeek.entries.first { it.name.take(2) == d } }.orEmpty()
            if (unit != Unit.WEEK && days.isNotEmpty() || unit != Unit.MONTH && "BYMONTHDAY" in parts) return null
            Repeat(unit, parts["INTERVAL"]?.toInt() ?: 1, days, parts["BYMONTHDAY"]?.toInt(), until)
        }.getOrNull()

        private const val NAME = "(?:mon|tue|wed|thu|fri|sat|sun)[a-z]*"
        private const val EVERY = "(?:every|each|har|हर|प्रति)"
        private const val NUMBER = "other|alternate|second|two|do|third|three|teen|four|char|five|six|\\d{1,2}"
        private fun words(any: String) = Regex("(?i)(?<![\\p{L}\\p{M}\\d])(?:$any)(?![\\p{L}\\p{M}])")

        private val range = words("$NAME ?(?:to|till|through|-|–) ?$NAME")
        private val hindiRange = words("se .{2,20} tak|से .{2,20} तक")
        private val workdays = words("weekdays|working days|(?:every|each) (?:weekday|working day)")
        private val weekends = words("weekends|(?:every|each|har) weekend")
        private val more = words("recur(?:s|ring|rent)?|(?:every|each) (?:first|second|third|fourth|last)|repeats|repeat (?:it |this )?(?:every|daily|weekly|monthly|yearly|on)|never ends?|remind (?:me |us )?(?:daily|weekly|monthly|yearly|annually)")
        private val except = words("except|but not|not (?:on )?(?=$NAME)|chh?od ?(?:kar|ke)|siv[ae]y?")

        /** Whether the message is about something that comes back. */
        fun isAsked(message: String) = DateCheck.repeats(message) || more.containsMatchIn(message) || workdays.containsMatchIn(message) || weekends.containsMatchIn(message) ||
            range.containsMatchIn(message) && DateCheck.asksReminder(message)

        private val often = words("$EVERY (?:\\d{1,2} |few |two |three |four |six |do |teen |char )?(?:hours?|minutes?|mins?|ghante?|minat)|(?:twice|thrice|\\d times) (?:a|every) (?:day|week|month)|hourly|every few \\p{L}+")
        private val nthDay = words("(?:first|second|third|fourth|last|1st|2nd|3rd|4th|pehla|pehle|aakhri) (?:$NAME|(?:working |week)?day)(?: of| in)?|last date")
        private val daily = words("daily|everyday|roz|roj|rozana|(?:every|each|har) (?:single )?(?:day|morning|evening|night|afternoon|noon|din|subah|shaa?m|raat)|रोज़?|हर (?:दिन|सुबह|शाम|रात)")
        private val spaced = words("(?:$EVERY )?($NUMBER) (days?|din|weeks?|hafte|months?|mahine|years?|saal|$NAME)|alternate (days?|weeks?|months?|$NAME)")
        private val yearly = words("yearly|annually|(?:every|each|har) (?:year|saal)|once a year|हर साल|every (?:\\d{1,2}(?:st|nd|rd|th)? )?(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*(?: \\d{1,2}(?:st|nd|rd|th)?)?")
        private val monthly = words("monthly|(?:every|each|har) (?:month|mahine)|once a month|of (?:the|each) month|हर महीने|every \\d{1,2}(?:st|nd|rd|th)")
        private val weekly = words("weekly|(?:every|each|har) (?:week|hafte)|once a week|हर (?:हफ्ते|हफ़्ते)")
        private val date = words("(\\d{1,2})(?:st|nd|rd|th)|(\\d{1,2}) ?(?:tarikh|taarikh|तारीख)|on (?:the )?(\\d{1,2})(?!\\d| ?(?:[ap]\\.?m|baje|o'?clock|[:.]\\d))")
        private val firstOfMonth = words("first (?:day )?of (?:every|each|the) month")
        private val starting = words("(?:starting|starts?|beginning|begins?)(?: from| on)?|from(?! \\d{1,2}(?:[:.]\\d\\d)? ?(?:[ap]m|to|-))")
        private val ending = words("until|till|up to|ending(?: on)?|ends? on")
        private val spanned = words("for (?:the )?(?:next )?(\\d{1,3}|one|two|three|four|six|a) (days?|weeks?|months?|years?)")
        private val numbers = mapOf("a" to 1, "one" to 1, "other" to 2, "alternate" to 2, "second" to 2, "two" to 2, "do" to 2, "third" to 3, "three" to 3, "teen" to 3, "four" to 4, "char" to 4, "five" to 5, "six" to 6)
        private fun number(word: String) = word.toIntOrNull() ?: numbers[word.lowercase()] ?: 1

        private const val HOW = "I can repeat an entry every day, on chosen weekdays, or every week, month or year. This one is only in your notes."

        /** [said] is a day that the message gives, for "every month" and "every year". Call it only if [isAsked]. */
        fun read(message: String, said: LocalDate?, today: LocalDate): Asked {
            fun no(why: String) = Asked(null, null, why)
            if (often.containsMatchIn(message) || nthDay.containsMatchIn(message) && !firstOfMonth.containsMatchIn(message)) return no(HOW)
            // The day after "until" or "starting" is not one of the days on which it comes back.
            var rest = message
            fun cut(words: Regex): LocalDate? {
                val m = words.find(rest) ?: return null
                val tail = rest.substring(m.range.last + 1).split(Regex("(?i) (?:at|until|till|every|each|to|for|and)\\b|[,;.!]")).first()
                val day = DateCheck.day(tail, today) ?: return null
                rest = rest.removeRange(m.range.first, m.range.last + 1 + tail.length)
                return day
            }
            val within = if (range.containsMatchIn(message) || hindiRange.containsMatchIn(message)) null else cut(ending)
            val from = if (range.containsMatchIn(message)) null else cut(starting)
            val until = within ?: spanned.find(rest)?.let { m ->
                val n = number(m.groupValues[1]).toLong()
                val first = from ?: today
                when (m.groupValues[2].lowercase().first()) { 'd' -> first.plusDays(n); 'w' -> first.plusWeeks(n); 'm' -> first.plusMonths(n); else -> first.plusYears(n) }.minusDays(1).also { rest = rest.removeRange(m.range) }
            }
            val short = Regex("(?i)\\b(?:every|each|on) (?:other |alternate )?$NAME\\b").containsMatchIn(rest)
            var days = if (DateCheck.namesWeekday(rest) || short || range.containsMatchIn(rest)) DateCheck.weekdaysIn(rest) else emptyList()
            val ranged = days.size == 2 && (range.containsMatchIn(rest) || hindiRange.containsMatchIn(rest))
            if (ranged) days = DayOfWeek.entries.filter { it in days[0]..days[1] }
            val without = days.isNotEmpty() && except.containsMatchIn(rest)
            if (without) days = DayOfWeek.entries - days.toSet()
            val step = spaced.find(rest)
            val every = step?.let { if (it.groupValues[1].isEmpty()) 2 else number(it.groupValues[1]) } ?: 1
            val unit = step?.let { it.groupValues[2] + it.groupValues[3] }?.lowercase()
            if (every !in 1..99) return no(HOW)
            fun made(repeat: Repeat) = Asked(repeat.copy(until = until), from)
            return when {
                yearly.containsMatchIn(rest) || unit != null && (unit.startsWith("year") || unit == "saal") -> if (said == null) no("Say the date too, such as \"every year on 12 March\". For now this is only in your notes.") else made(Repeat(Unit.YEAR, every))
                monthly.containsMatchIn(rest) || unit != null && (unit.startsWith("month") || unit == "mahine") -> {
                    val day = date.find(rest)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toInt() ?: if (firstOfMonth.containsMatchIn(rest)) 1 else said?.dayOfMonth
                    when {
                        days.isNotEmpty() -> no(HOW)
                        day == null || day !in 1..31 -> no("Say the day of the month too, such as \"every month on the 5th\". For now this is only in your notes.")
                        else -> made(Repeat(Unit.MONTH, every, dayOfMonth = day))
                    }
                }
                // "Every day, to prepare for the test on Monday" names a day that is not the rule.
                (daily.containsMatchIn(rest) || unit != null && (unit.startsWith("day") || unit == "din")) && !ranged && !without -> made(Repeat(Unit.DAY, every))
                days.size == 7 -> made(Repeat(Unit.DAY))
                days.isNotEmpty() -> made(Repeat(Unit.WEEK, every, days))
                workdays.containsMatchIn(rest) -> made(Repeat(Unit.WEEK, 1, WORK))
                weekends.containsMatchIn(rest) -> made(Repeat(Unit.WEEK, 1, DayOfWeek.entries.drop(5)))
                weekly.containsMatchIn(rest) || unit != null && (unit.startsWith("week") || unit == "hafte") -> made(Repeat(Unit.WEEK, every, listOf((from ?: said ?: today).dayOfWeek)))
                else -> made(Repeat(Unit.DAY))
            }
        }
    }
}
