package dev.noteschat.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What came out of a message about an alarm. With [rest], the message also asks for something else. */
data class AlarmAnswer(val text: String, val card: Card.Alarm? = null, val rest: Boolean = false)

/**
 * Turns "wake me at 6" into an alarm for the user to confirm. It asks the model short questions, like [WhenForm], and is
 * not one more tool of the chat: a longer prompt is slower, and makes digits come out wrong on the phone's GPU.
 */
class AlarmForm(private val asker: Asker) {

    /** Null if the message is not about an alarm after all, as in "the fire alarm needs a battery". */
    suspend fun read(message: String, now: LocalDateTime, newId: () -> String): AlarmAnswer? {
        val intro = "Read this message from a user.\nMessage: \"${message.take(1500)}\"\n" +
            "In Hindi: uthana and jagana are to wake somebody, roz is every day, baje is o'clock.\nAnswer every question with one of its options and nothing else.\n\n"
        var label = ""
        var rest = false
        var often: String? = null
        var repeats = repeats(message)
        val named = DateCheck.weekdaysIn(message)
        val what = asker.interview(intro) { ask ->
            val what = Options.pick(ask, "What does the user want? set: a new alarm on the phone's clock, or to be woken up. cancel: change or remove an alarm. ask: know which alarms there are. other: anything else, such as a note.", listOf(SET, CANCEL, ASK, OTHER))
            if (what == SET) {
                rest = Options.pick(ask, "Does the user also want something else, besides the alarm?", listOf("yes", "no")) == "yes"
                // "On Sunday and Tuesday" is several days, but "on Sunday, I fly on Monday" is one.
                if (!repeats && named.size > 1) repeats = Options.pick(ask, "Should the alarm ring on each of these days: ${named.joinToString { it.name.lowercase().replaceFirstChar(Char::uppercase) }}?", listOf("yes", "no")) == "yes"
                if (repeats) often = Options.pick(ask, "How often does the alarm ring?", listOf("every day", "Monday to Friday", "weekends", "certain days"))
                label = ask("What is the alarm for? If the message gives the alarm a name, answer with that name. Otherwise answer with 1 to 4 words from the message. If it does not say, answer: nothing")
            }
            what
        }
        return when (if (what == SET && changing.containsMatchIn(message)) CANCEL else what) {
            SET -> alarm(message, now, repeats, often, clean(label, message), rest, newId)
            CANCEL -> AlarmAnswer("I can set alarms, but Android does not let me change or delete them. Please do that in the Clock app.")
            ASK -> AlarmAnswer("Android does not let me see your alarms. Please look in the Clock app.")
            else -> null
        }
    }

    private suspend fun alarm(message: String, now: LocalDateTime, repeats: Boolean, often: String?, label: String, rest: Boolean, newId: () -> String): AlarmAnswer {
        val days = if (repeats) days(message, often) ?: return AlarmAnswer("On which days should the alarm ring? $AGAIN", rest = rest) else emptyList()
        val at = after(message, now) ?: run {
            val said = WhenForm(asker).fill(message, now)
            val time = said.time ?: return AlarmAnswer(ASK_TIME, rest = rest)
            if (said.unsure && days.isEmpty()) return AlarmAnswer("Which day do you mean? Please say it again with the full name of the day.", rest = rest)
            if (days.isNotEmpty()) next(now, time) { it in days } else DateCheck.moment(said.date, time, message, now)
        }
        if (at <= now) return AlarmAnswer("${show(at)} has passed already, so I set no alarm.", rest = rest)
        // Another app can only give the clock an hour and a minute. It would then ring on the wrong day.
        if (days.isEmpty() && at > now.plusDays(1)) return AlarmAnswer(
            "Android lets me set alarms only for the next 24 hours, and ${show(at)} is later. I can put a reminder in your calendar instead. Just ask: \"remind me on ${at.format(DAY)} at ${at.format(CLOCK).lowercase()}\".",
            rest = rest,
        )
        return AlarmAnswer(if (DateCheck.times(message) > 1 || more.containsMatchIn(message)) "I can set one alarm at a time. Shall I set this one? Then ask for the other." else "Shall I set this alarm?", Card.Alarm(newId(), at, days, label.ifEmpty { plainName(message, at.hour) }), rest)
    }

    private fun next(now: LocalDateTime, time: LocalTime, on: (DayOfWeek) -> Boolean): LocalDateTime =
        (0L..7L).map { now.toLocalDate().plusDays(it).atTime(time) }.first { it > now && on(it.dayOfWeek) }

    /** The user's own words come first. The model's choice counts only if they name no day. */
    private fun days(message: String, often: String?): List<DayOfWeek>? {
        var named = DateCheck.weekdaysIn(message)
        // "Monday to Friday" means the days between them, too.
        if (named.size == 2 && dayRange.containsMatchIn(message)) named = DayOfWeek.entries.filter { it in named[0]..named[1] }
        if (named.isNotEmpty() && except.containsMatchIn(message)) named = DayOfWeek.entries - named.toSet()
        val work = DayOfWeek.entries.take(5)
        return when {
            named.isNotEmpty() -> named
            weekdays.containsMatchIn(message) || often == "Monday to Friday" -> work
            weekend.containsMatchIn(message) || often == "weekends" -> DayOfWeek.entries.drop(5)
            often == "every day" -> DayOfWeek.entries
            else -> null
        }
    }

    /** So that the clock shows a name for every alarm. */
    private fun plainName(message: String, hour: Int) = when {
        waking.containsMatchIn(message) -> "Wake up"
        hour in 4..11 -> "Morning alarm"
        hour in 12..16 -> "Afternoon alarm"
        hour in 17..20 -> "Evening alarm"
        else -> "Night alarm"
    }

    private fun clean(label: String, message: String): String = label.lineSequence().first().trim().trim('"', '.', '*', '\'').take(40)
        .replace(around, "").trim()
        .takeUnless { it.isBlank() || nothing.containsMatchIn(it) || onlyTime.containsMatchIn(it) || it.any(Char::isDigit) || DateCheck.namesDay(it) || NoteSearch.covered(it, message) < 0.5 }.orEmpty().replaceFirstChar(Char::uppercase)

    companion object {
        private const val SET = "set"
        private const val CANCEL = "cancel"
        private const val ASK = "ask"
        private const val OTHER = "other"
        private const val AGAIN = "Please say it again with the days."

        /** The next message answers this one. */
        const val ASK_TIME = "At what time should the alarm ring?"

        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

        private val alarm = Regex("(?i)\\balarms?\\b|अलार्म|\\bwake me\\b|\\b(jaga|utha)a? ?(dena|do|dijiye|dijiyega)\\b|\\b(mujhe|muje) .*\\b(uthana|jagana)\\b|जगा ?(देना|दो)|उठा ?(देना|दो)")
        private val nothing = Regex("(?i)\\b(nothing|alarm|none|not said)\\b")
        private val waking = Regex("(?i)\\b(wake|jaga\\w*|utha\\w*)\\b|जगा|उठा")

        /** "Wake me up for the gym" and "flight hai" are about the gym and the flight. */
        private val around = Regex("(?i)^(to )?wake( me)?( up)?( (for|to))?\\b( (the|my|a|an)\\b)?|^(for )?(the|my|a|an) |^for | (hai|ke liye|ka|ki)$")
        // "6 am" or "subah" is no reason for an alarm.
        private val onlyTime = Regex("(?i)\\b(wake|jaga\\w*|utha\\w*|noon|midnight|tonight|every|daily|roz|har|weekdays?|weekends?|recurring|repeat\\w*)\\b|^(mornings?|evenings?|night|subah|shaa?m|raat|dopahar)$")
        private val changing = Regex("(?i)^(please )?(change|move|shift|cancel|delete|remove|stop|turn off|switch off)\\b.{0,30}\\balarm|\\balarm\\b.{0,20}\\b(badal|hata|band kar|cancel kar)")
        private val weekdays = Regex("(?i)\\bweekdays?\\b|\\bworking days?\\b")
        private val weekend = Regex("(?i)\\bweekends?\\b")
        private const val UNIT = "(minutes?|mins?|minat|hours?|hrs?|ghante|ghanta)"
        private val inTime = Regex("(?i)\\b(?:in|after) ((?:(?:\\d{1,3}|an?|half an) ?$UNIT\\b(?: and | aur | )?)+)|\\b((?:\\d{1,3} ?$UNIT (?:and |aur )?)+)(?:baad|mein|me|later|from now)\\b")
        private val part = Regex("(?i)(\\d{1,3}|half an|an?) ?$UNIT")
        private val halves = Regex("(?i)\\b(sadhe|saadhe|dedh|dhai|half)\\b(?! an hour)|\\band a half\\b")

        /** Whether it is worth asking the model. */
        fun mayBe(message: String) = alarm.containsMatchIn(message)

        private const val DAY_NAME = "(mon|tue|wed|thu|fri|sat|sun)[a-z]*"
        private val dayRange = Regex("(?i)\\b$DAY_NAME ?(to|till|through|se|-|–) ?$DAY_NAME\\b")
        private val except = Regex("(?i)\\b(except|but not|not (?:on )?(?=$DAY_NAME)|chh?od ?(?:kar|ke)|siv[ae]y?)\\b")

        /** "At 6 and 7 am" are two alarms. */
        private val more = Regex("(?i)\\d ?(am|pm|baje)? ?(and|aur|,|&) ?\\d{1,2}(:\\d\\d)? ?(am|pm|baje)")

        private val recurs = Regex("(?i)\\brecur\\w*|\\brepeat(s|ed|edly)?\\b|\\b(never ends?)\\b")

        private fun repeats(message: String) = DateCheck.repeats(message) || recurs.containsMatchIn(message) || dayRange.containsMatchIn(message) || weekdays.containsMatchIn(message) || weekend.containsMatchIn(message)

        /** "In 20 minutes" needs no model. */
        private fun after(message: String, now: LocalDateTime): LocalDateTime? {
            if (halves.containsMatchIn(message)) return null
            val m = inTime.findAll(message).toList().singleOrNull() ?: return null
            val minutes = part.findAll(m.value).sumOf { p ->
                val hours = p.groupValues[2].lowercase().first().let { it == 'h' || it == 'g' }
                when (val n = p.groupValues[1].lowercase()) { "a", "an" -> if (hours) 60L else 1L; "half an" -> 30L; else -> n.toLong() * if (hours) 60 else 1 }
            }
            // The clock has no seconds. Up, so that a minute is not lost.
            return now.plusMinutes(minutes).let { if (it.second > 0) it.plusMinutes(1) else it }.withSecond(0).withNano(0)
        }

        private fun show(at: LocalDateTime) = "${at.format(DAY)}, ${at.format(CLOCK).lowercase()}"

        /** For the card, such as "6:30 am tomorrow" or "6:30 am every Monday and Friday". */
        fun describe(card: Card.Alarm, today: LocalDate): String {
            val names = card.days.sorted().map { it.name.lowercase().replaceFirstChar(Char::uppercase) }
            val on = when {
                card.days.size == 7 -> "every day"
                card.days.sorted() == DayOfWeek.entries.take(5) -> "Monday to Friday"
                names.size > 1 -> "every ${names.dropLast(1).joinToString()} and ${names.last()}"
                names.size == 1 -> "every ${names.single()}"
                card.at.toLocalDate() == today -> "today"
                card.at.toLocalDate() == today.plusDays(1) -> "tomorrow, ${card.at.format(DAY)}"
                else -> card.at.format(DAY)
            }
            return "${card.at.format(CLOCK).lowercase()} $on"
        }

        /** A single alarm that was confirmed too late would ring on another day than the card says. */
        fun stillRight(card: Card.Alarm, now: LocalDateTime) = card.days.isNotEmpty() || card.at > now && card.at <= now.plusDays(1)
    }
}
