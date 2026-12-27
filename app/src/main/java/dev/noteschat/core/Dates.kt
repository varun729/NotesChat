package dev.noteschat.core

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A saved "tomorrow" is wrong a day later. This keeps the user's words and adds the date beside them:
 * exactly for words with one meaning, and otherwise as the day the line was written. A weekday can be
 * the last one or the next one, and Hindi "kal" is yesterday or tomorrow, so those are not guessed.
 */
object Dates {
    private val short = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val long = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
    private const val MONTHS = "(jan(uary)?|feb(ruary)?|mar(ch)?|apr(il)?|may|june?|july?|aug(ust)?|sept?(ember)?|oct(ober)?|nov(ember)?|dec(ember)?)"
    private val exact = Regex("(?i)\\b(day after tomorrow|tomorrow|today|tonight|yesterday)\\b")
    private val vague = Regex(
        "(?i)(?<!every )(?<!each )\\b(mon|tues|wednes|thurs|fri|satur|sun)day\\b|\\b(this|next|last) (week|weekend|month|year)\\b|" +
            "\\b(aaj|kal|parson?|(som|mangal|budh|guru|shukra?|shani|ravi)[vw]aa?r|itwaa?r)\\b|" +
            "(?<![\\p{L}\\p{M}])(आज|कल|परसों|(सोम|मंगल|बुध|गुरु|शुक्र|शनि|रवि)वार|इतवार)(?![\\p{L}\\p{M}])",
    )
    private val dated = Regex(
        "(?i)\\b\\d{1,2}(st|nd|rd|th)? (of )?$MONTHS\\b|\\b$MONTHS \\d{1,2}\\b|\\d{1,4}[/-]\\d{1,2}[/-]\\d{1,4}",
    )

    fun pin(text: String, today: LocalDate): String = text.split("\n").joinToString("\n") { line ->
        when {
            dated.containsMatchIn(line) -> line
            exact.containsMatchIn(line) -> exact.replace(line) { "${it.value} (${day(it.value, today).format(short)})" }
            vague.containsMatchIn(line) -> "$line (noted ${today.format(long)})"
            else -> line
        }
    }

    private fun day(word: String, today: LocalDate): LocalDate = when (word.lowercase()) {
        "day after tomorrow" -> today.plusDays(2)
        "tomorrow" -> today.plusDays(1)
        "yesterday" -> today.minusDays(1)
        else -> today
    }
}
