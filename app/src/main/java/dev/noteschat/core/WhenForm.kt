package dev.noteschat.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Puts short questions to the model, away from the chat. Each interview is a small conversation of its own.
 * That matters on the phone: with 16-bit numbers the GPU mixes up digits after about 2,048 tokens.
 */
interface Asker {
    suspend fun <T> interview(intro: String, questions: suspend (suspend (String) -> String) -> T): T
}

/** What a message says about time. Null is what it does not say. */
data class When(
    val date: LocalDate?, val time: LocalTime?, val end: LocalTime?,
    /** The model named a weekday that is not in the message. Then no day may be guessed. */
    val unsure: Boolean = false,
)

/** Asks for the day and time piece by piece, with options to pick from, instead of a whole date that a small model gets wrong. */
class WhenForm(private val asker: Asker) {
    private var made = false

    /** With [about], only that part of the message counts. With [change], it is about moving that entry. */
    suspend fun fill(message: String, now: LocalDateTime, about: String? = null, change: Entry? = null): When {
        val intro = buildString {
            append("Read this message from a user.\nMessage: \"${message.take(1500)}\"\n")
            // Not the time: the model gives it as the answer when the message has none.
            append("It was written on ${now.format(NOW)}. ")
            append("In Hindi: aaj is today, kal is tomorrow, parso is the day after tomorrow, subah is morning, dopahar is noon, shaam is evening, raat is night, baje is o'clock.\n")
            if (change != null) append("The user wants to change \"${change.title}\", which is on ${change.whenText}. The questions are about the new day and time, not the old one.\n")
            else if (about != null) append("The questions are only about this part: \"${about.take(200)}\"\n")
            append("Answer every question with one of its options and nothing else.\n\n")
        }
        val asked = asker.interview(intro) { ask ->
            made = false
            val timed = yes(ask, "Does the message say a time of the day, such as an hour?")
            When(day(ask, now.toLocalDate(), change != null, message), if (timed) time(ask, "start") else null, if (timed && span.containsMatchIn(message)) time(ask, "end") else null, made)
        }
        return checked(asked, message, now.toLocalDate(), about, change).also { Log.i("WhenForm", "asked: $asked, used: $it") }
    }

    private suspend fun day(ask: suspend (String) -> String, today: LocalDate, change: Boolean, message: String): LocalDate? {
        if (!yes(ask, "Does the message say a day or a date, such as tomorrow, Monday or 5 May?")) return null
        val none = if (change) "same day" else "no day"
        val names = DayOfWeek.entries.map { it.name.lowercase().replaceFirstChar(Char::uppercase) }
        return when (val day = Options.pick(ask, "Which day does the message give?", listOf("today", "tomorrow", "day after tomorrow") + names + listOf("a date", "another day", none))) {
            "today" -> today
            "tomorrow" -> today.plusDays(1)
            "day after tomorrow" -> today.plusDays(2)
            "a date" -> date(ask, today, message)
            "another day" -> {
                val days = (0L..14L).map(today::plusDays)
                Options.pick(ask, "Which of these days is it?", days.map { it.format(LISTED) } + "none of these")?.let { shown -> days.find { it.format(LISTED) == shown } }
            }
            null, none -> null
            // On a Sunday, "on Sunday" is not today. A weekday that the user has not written is made up.
            else -> (1L..7L).map(today::plusDays).first { it.dayOfWeek == DayOfWeek.entries[names.indexOf(day)] }.takeIf { DateCheck.namesWeekday(message) }.also { made = it == null && DateCheck.mayNameWeekday(message) }
        }
    }

    private suspend fun date(ask: suspend (String) -> String, today: LocalDate, message: String): LocalDate? {
        val day = Options.pick(ask, "Which day of the month?", (1..31).map { "$it" })?.toInt() ?: return null
        val months = Month.entries.map { it.name.lowercase().replaceFirstChar(Char::uppercase) }
        val month = Options.pick(ask, "Which month?", months)?.let { months.indexOf(it) + 1 } ?: return null
        // The model tends to name this year, although the message does not.
        val year = if (!Regex("\\b20\\d\\d\\b").containsMatchIn(message)) null else Options.pick(ask, "Which year?", listOf("${today.year}", "${today.year + 1}", "not said"))?.toIntOrNull()
        fun on(year: Int) = runCatching { LocalDate.of(year, month, day) }.getOrNull()
        return if (year != null) on(year) else on(today.year)?.takeIf { it >= today } ?: on(today.year + 1)
    }

    private suspend fun time(ask: suspend (String) -> String, which: String): LocalTime? {
        val hour = Options.pick(ask, "On a 12-hour clock, which is the hour of the $which time?", (1..12).map { "$it" } + "no time given")?.toIntOrNull() ?: return null
        val minute = Options.pick(ask, "Which are the minutes of the $which time?", listOf("00", "15", "30", "45", "other"))
            .let { if (it == "other") Options.pick(ask, "Which minute exactly?", MINUTES) else it }?.toInt() ?: 0
        val half = Options.pick(ask, "Is the $which time am or pm? If the message does not say, choose what is usual for this.", listOf("am", "pm")) ?: return null
        return LocalTime.of(hour % 12 + if (half == "pm") 12 else 0, minute)
    }

    private suspend fun yes(ask: suspend (String) -> String, question: String) = Options.pick(ask, question, listOf("yes", "no")) != "no"

    /** Where the user's own words leave no doubt, they decide. */
    private fun checked(asked: When, message: String, today: LocalDate, about: String?, change: Entry?): When {
        if (about != null) {
            // One day in the message, as in "tomorrow dentist at 4 and haircut at 6", holds for all its events.
            val day = DateCheck.day(about, today) ?: DateCheck.day(message, today)
            val time = DateCheck.clockTime(about)?.let(LocalTime::parse)?.takeIf { asked.time != null && it.hour % 12 != asked.time.hour % 12 && Numbers.unknown(about, listOf(message)).isEmpty() }
            return When(day ?: asked.date, time ?: asked.time, asked.end, asked.unsure && day == null)
        }
        val day = DateCheck.day(message, today)?.takeUnless { change != null && it == change.start.toLocalDate() }
        // "Move the 10 am call to 3": the old time is not the new one.
        val clock = DateCheck.clockTime(message)?.let(LocalTime::parse)?.takeUnless { change != null && it == change.start.toLocalTime() }
        val model = asked.time
        val time = when {
            clock == null -> model
            model == null -> clock
            // "At 6" does not say which half of the day, so that part comes from the model.
            model.hour % 12 == clock.hour % 12 -> if (DateCheck.namesHalf(message)) clock else LocalTime.of(model.hour, clock.minute)
            // The model read another number of the message as the hour. The words are then not as clear as they look.
            model.hour % 12 != clock.hour % 12 && DateCheck.hoursIn(message).any { it % 12 == model.hour % 12 } -> model
            else -> clock
        }
        return When(day ?: asked.date, time, asked.end, asked.unsure && day == null)
    }

    private companion object {
        val MINUTES = (0..59).map { "%02d".format(it) }
        val NOW: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)
        val LISTED: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
        val span = Regex("(?i)\\d.*\\b(to|till|until|se|tak)\\b.*\\d|\\d ?[-–] ?\\d|से.*\\d|तक")
    }
}

/** Questions with options to choose from. */
object Options {
    private val minutes = (0..59).map { "%02d".format(it) }

    /** The first answer that is one of the options. A model may add words around it. */
    suspend fun pick(ask: suspend (String) -> String, question: String, options: List<String>): String? {
        val said = ask("$question\nOptions: ${options.joinToString(", ")}").lowercase().trim().trim('.', '"', '*', '\'')
        val found = options.find { it.lowercase() == said }
            ?: options.filter { it.toIntOrNull() != null && it.toInt() == said.toIntOrNull() }.singleOrNull()
            // "40" is a good answer to the minutes, even if it should have been "other".
            ?: minutes.find { "other" in options && it == said }
            ?: options.sortedByDescending { it.length }.firstOrNull { Regex("(?<![\\p{L}\\d])${Regex.escape(it.lowercase())}(?![\\p{L}\\d])").containsMatchIn(said) }
        Log.d("Options", "$question $said -> $found")
        return found
    }
}
