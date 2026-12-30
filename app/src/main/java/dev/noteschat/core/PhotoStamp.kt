package dev.noteschat.core

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Many cameras print the date, the time and the name of the phone on a photo. That is no part of the note in the
 * picture, and would be taken for the time of a reminder. Lines are only left out if they hold nothing else, and the
 * time is that of the photo itself.
 */
object PhotoStamp {
    private const val MONTHS = "jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec"
    private val yearFirst = Regex("(?<!\\d)(\\d{4})[-/.: ](\\d{1,2})[-/.: ](\\d{1,2})(?!\\d)")
    private val yearLast = Regex("(?<!\\d)(\\d{1,2})[-/. ](\\d{1,2})[-/. ](\\d{4}|\\d{2})(?![\\d:])")
    private val dayMonth = Regex("(?i)(?<!\\d)(\\d{1,2})(?:st|nd|rd|th)?[ -]($MONTHS)[a-z]*[., -]*(\\d{4})(?!\\d)")
    private val monthDay = Regex("(?i)\\b($MONTHS)[a-z]*\\.? (\\d{1,2})(?:st|nd|rd|th)?,? *(\\d{4})(?!\\d)")
    private val clock = Regex("(?i)(?<![\\d:])(\\d{1,2})[:.](\\d{2})(?:[:.]\\d{2})?(?: ?([ap])\\.?m\\b\\.?)?(?![\\d:])")
    private val phone = Regex("(?i)(?:shot (?:on|with|by) (?:my )?.{2,30}|(?:samsung )?galaxy [a-z]+ ?\\d+[a-z+]*(?: ?(?:ultra|plus|fe|edge))?(?: 5g)?)")
    private val around = Regex("(?i)\\b(?:(?:mon|tues?|wed(?:nes)?|thu(?:rs?)?|fri|sat(?:ur)?|sun)(?:day)?|at)\\b|[\\s,.|·•()-]")

    /** [text] without the lines that the camera printed at [taken]. */
    fun remove(text: String, taken: LocalDateTime): String {
        val lines = text.lines()
        // What each line is made of: a date, a time and a phone, or nothing of that if it says anything else.
        val parts = lines.map { line ->
            var rest = line
            fun take(found: MatchResult?) = (found != null).also { if (found != null) rest = rest.replaceFirst(found.value, " ") }
            val phoneHere = take(phone.find(rest)?.takeIf { it.value.length > 5 && (it.range.first == 0 || rest.take(it.range.first).none(Char::isLetter)) && !it.value.startsWith("shot", ignoreCase = true) || phone.matches(rest.trim()) })
            val date = take(dates(rest).firstOrNull { it.second == taken.toLocalDate() }?.first)
            val time = take(clock.findAll(rest).firstOrNull { near(it, taken) })
            if (rest.replace(around, "").isEmpty()) Part(date, time, phoneHere) else Part()
        }
        val gone = lines.indices.filter { i ->
            val here = parts[i]
            // "30 Dec 2026" alone can be written on the paper. With a time or a phone next to it, it is a stamp.
            val beside = listOfNotNull(parts.getOrNull(i - 1), parts.getOrNull(i + 1))
            here.phone || here.date && here.time || here.date && beside.any { it.time || it.phone } || here.time && beside.any { it.date }
        }.toSet()
        return lines.filterIndexed { i, _ -> i !in gone }.joinToString("\n").trim()
    }

    private data class Part(val date: Boolean = false, val time: Boolean = false, val phone: Boolean = false)

    private fun dates(line: String): List<Pair<MatchResult, LocalDate>> {
        fun day(y: String, m: Int, d: String) = runCatching { LocalDate.of(y.toInt().let { if (it < 100) 2000 + it else it }, m, d.toInt()) }.getOrNull()
        fun month(name: String) = MONTHS.split("|").indexOf(name.lowercase()) + 1
        return yearFirst.findAll(line).map { it to listOf(day(it.groupValues[1], it.groupValues[2].toInt(), it.groupValues[3])) }.plus(
            // Both 30/12/2026 and 12/30/2026.
            yearLast.findAll(line).map { m -> m.groupValues.let { (_, a, b, y) -> m to listOf(day(y, b.toInt(), a), day(y, a.toInt(), b)) } },
        ).plus(dayMonth.findAll(line).map { m -> m.groupValues.let { (_, d, mo, y) -> m to listOf(day(y, month(mo), d)) } })
            .plus(monthDay.findAll(line).map { m -> m.groupValues.let { (_, mo, d, y) -> m to listOf(day(y, month(mo), d)) } })
            .flatMap { (match, days) -> days.filterNotNull().map { match to it } }.toList()
    }

    private fun near(found: MatchResult, taken: LocalDateTime): Boolean {
        val (_, h, m, half) = found.groupValues
        val hours = when {
            half.isEmpty() -> listOf(h.toInt(), h.toInt() % 12 + 12) // Some leave out am and pm.
            half.lowercase() == "p" -> listOf(h.toInt() % 12 + 12)
            else -> listOf(h.toInt() % 12)
        }
        return hours.any { hour ->
            runCatching { LocalTime.of(hour, m.toInt()) }.getOrNull()?.let { Duration.between(it, taken.toLocalTime()).abs() <= Duration.ofMinutes(5) } == true
        }
    }
}
