package dev.noteschat.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** The tools the model can call, in the OpenAPI form that LiteRT-LM expects. */
object ToolSpecs {
    private const val ID = """"note_id":{"type":"integer","description":"The number in [note N]"}"""
    private const val N = """"note_id":{"type":"integer"}"""
    private const val E = """"event_id":{"type":"integer","description":"The number in [event N]"}"""

    val all: List<String> = listOf(
        spec("search_notes", "Find notes by keywords. An empty query lists every note title.",
            """"query":{"type":"string"}""", "query"),
        spec("read_note", "Read a note with its line numbers.",
            """$ID,"start_line":{"type":"integer","description":"First line to read, default 1"}""", "note_id"),
        spec("create_note", "Save new information as a new note. Happens immediately.",
            """"title":{"type":"string","description":"Short topic, 1 to 5 words"},"text":{"type":"string","description":"What to save. A list has one item per line, like milk\\neggs\\nbread"}""",
            "title", "text"),
        spec("append_to_note", "Add new lines at the end of an existing note. Happens immediately.",
            """$ID,"text":{"type":"string","description":"Only the new text. Several items go on separate lines, like tea\\nsugar"}""", "note_id", "text"),
        spec("replace_line", "Ask the user to approve changing one existing line, or taking part of it away.",
            """$ID,"line":{"type":"integer"},"new_text":{"type":"string","description":"The whole new line"}""",
            "note_id", "line", "new_text"),
        spec("delete_lines", "Ask the user to approve deleting whole lines from a note. Everything on each line is lost.",
            """$ID,"lines":{"type":"array","items":{"type":"integer"}}""", "note_id", "lines"),
        spec("rename_note", "Ask the user to approve a new title.",
            """$ID,"new_title":{"type":"string"}""", "note_id", "new_title"),
        spec("add_instruction", "Remember a lasting rule for how to handle all future messages. Not for notes or tasks.",
            """"rule":{"type":"string","description":"The rule as one clear sentence"}""", "rule"),
        spec("rewrite_instructions", "Ask the user to approve a new wording of all their instructions together. Only when they ask to reorganise, combine or shorten them.",
            """"text":{"type":"string","description":"Every rule, none left out, as one clear paragraph unless the user wants another form"}""", "text"),
        spec("delete_note", "Ask the user to approve deleting a whole note.", ID, "note_id"),
    )

    /** Added to [all] while a calendar is connected. */
    val calendar: List<String> = listOf(
        spec("save_event", "Save something that happens or is due on a certain day, or a reminder. Puts a line in a note and an entry in the calendar. Happens immediately.",
            """"text":{"type":"string","description":"The line for the note, in the user's words"},"title":{"type":"string","description":"For the calendar, 1 to 6 words"},"place":{"type":"string"},"remind":{"type":"boolean","description":"true if the user wants to be reminded to do something"},"note":{"type":"string","description":"Title of the note that the user's instructions name for this, or that fits best. If none does: Reminders"}""",
            "text", "title", "note"),
        spec("find_events", "List the calendar between two dates.", """"from":{"type":"string","description":"YYYY-MM-DD"},"to":{"type":"string"}""", "from", "to"),
        spec("change_event", "Ask the user to approve a new time or title for an event, or marking it done. Also changes its line in the note.",
            """$E,"title":{"type":"string"},"text":{"type":"string","description":"The whole new line for the note, if its words change"},"done":{"type":"boolean"}""", "event_id"),
        spec("cancel_event", "Ask the user to approve removing an event and its line in the note.", E, "event_id"),
    )

    /** The same tools with only the descriptions that a name does not make clear. */
    val short: List<String> = listOf(
        spec("search_notes", "Find notes by keywords. Empty lists all titles.", """"query":{"type":"string"}""", "query"),
        spec("read_note", "Read a note.", """$N,"start_line":{"type":"integer"}""", "note_id"),
        spec("create_note", "Save new information as a new note.", """"title":{"type":"string","description":"1 to 5 words"},"text":{"type":"string"}""", "title", "text"),
        spec("append_to_note", "Add only the new lines to a note.", """$N,"text":{"type":"string"}""", "note_id", "text"),
        spec("replace_line", "Ask to change one line, or take part of it away.", """$N,"line":{"type":"integer"},"new_text":{"type":"string","description":"The whole new line"}""", "note_id", "line", "new_text"),
        spec("delete_lines", "Ask to delete whole lines.", """$N,"lines":{"type":"array","items":{"type":"integer"}}""", "note_id", "lines"),
        spec("rename_note", "Ask to change a title.", """$N,"new_title":{"type":"string"}""", "note_id", "new_title"),
        spec("add_instruction", "Add one lasting rule for you.", """"rule":{"type":"string"}""", "rule"),
        spec("rewrite_instructions", "Ask to reword all rules together.", """"text":{"type":"string"}""", "text"),
        spec("delete_note", "Ask to delete a whole note.", N, "note_id"),
    )

    private fun spec(name: String, description: String, properties: String, vararg required: String) =
        """{"name":"$name","description":"$description","parameters":{"type":"object","properties":{$properties},""" +
            """"required":[${required.joinToString(",") { "\"$it\"" }}]}}"""
}

/**
 * Runs the model's tool calls. Additions are written at once; anything that would alter existing
 * text only produces a [Card.Proposal]. One instance serves one user message.
 */
class NoteTools(
    private val notes: AppendOnlyNotes,
    private val userMessage: String,
    private val today: LocalDate,
    private val pending: List<Change>,
    private val newId: () -> String,
    /** A link to the sound of this message. It is added below the first text that goes into a note. */
    private val recording: String? = null,
    private val kind: Kind = Kind.SEVERAL,
    private val meaning: Meaning? = null,
    private val room: Room = Room.FULL,
    /** The calendar, if one is connected. */
    private val agenda: AddOnlyAgenda? = null,
    private val links: EventLinks? = null,
    private val now: LocalDateTime = today.atTime(12, 0),
    /** The last messages, which may hold numbers that this one refers to. */
    private val earlier: List<String> = emptyList(),
    private val onCard: (Card) -> Unit,
) {
    private val done = mutableSetOf<Pair<String, Map<String, Any?>>>()
    private val proposed = pending.toMutableSet()

    private var recordingUsed = recording == null
    private val fromPhoto = recording != null && Recordings.names(recording).any(Recordings::isPhoto)

    /** The note that got the photo. */
    private var photoNote: Long? = null

    /** Lines of the photo that the model has left out go below the rest, because the note should have all of them. */
    fun addLeftOut() {
        val note = photoNote?.takeIf { fromPhoto }?.let(notes::get) ?: return
        val there = NoteSearch.tokens(addedNow.joinToString("\n")).toSet() + Numbers.of(addedNow.joinToString("\n"))
        val left = userMessage.lines().map(String::trim).filter { line ->
            val words = NoteSearch.tokens(line)
            words.isNotEmpty() && (words.count { it in there } * 2 < words.size || Numbers.of(line).any { it.length > 2 && it !in there }) && !request.containsMatchIn(line) &&
                // The date is in the line of the event already.
                !(madeNow.isNotEmpty() && (DateCheck.namesDay(line) || DateCheck.namesTime(line)) && line.length < 25 && Numbers.of(line).none { it.length > 4 })
        }
        if (left.isEmpty()) return
        val text = left.joinToString("\n")
        notes.append(note.id, text) ?: return
        onCard(Card.Added(newId(), note.id, note.title, text, createdNote = false))
    }
    private var askedForAll = false
    private val addedNow = mutableSetOf<String>()
    private val onlyAddsRule = kind != Kind.SEVERAL && WithInstructions.onlyAdds(userMessage)

    /** A tool that should have saved or proposed something could not. */
    var failedToWrite = false
        private set

    /** A tool that saves or proposes something ran without an error, also if there was nothing new in it. */
    var wrote = false
        private set

    /** A calendar entry could not be made, so the text is only in the notes. */
    var calendarFailed = false
        private set
    private var askedForEvent = false
    private var askedAboutPast = false
    private var askedForWords = false

    /** Why an event is only in the notes, for the user. */
    val noEntry: String? get() = notScheduledYet.entries.joinToString("\n") { (title, why) -> if (addedNow.size > 1) "$title: $why" else why }.ifEmpty { null }
    private val notScheduledYet = mutableMapOf<String, String>()

    /** What the model wanted to put in the calendar when a tool refused. */
    private var refusedEvent: Map<String, Any?> = emptyMap()

    /** The model stopped before there was a calendar entry, though the message seems to ask for one. */
    var notScheduled = false
        private set
    private val madeNow = mutableSetOf<Long>()
    private val doubtedDates = mutableSetOf<LocalDate>()
    private val proposedEvents = mutableSetOf<List<EntryChange>>()

    private val _refused = mutableListOf<String>()

    /** Texts that the model tried to save, and that no later call has saved. */
    val refused: List<String> get() = _refused

    private val known = listOf(userMessage) + earlier
    private val inNotes by lazy { notes.all().flatMapTo(HashSet()) { Numbers.of(it.body) } }

    /** A line with a number that the user never gave is replaced by the user's own words. */
    private fun exact(text: String): String {
        if (MESSAGE_TOKEN in text) return text
        // The user has checked what was read from the photo, so nobody may write it in other words.
        if (fromPhoto && !NoteSearch.tokens(userMessage).toSet().containsAll(NoteSearch.tokens(text))) return MESSAGE_TOKEN
        val used = mutableSetOf<String>()
        return text.split("\n").mapNotNull { line ->
            // A long number may also come from a note. A short one is in some note by chance too often.
            val wrong = Numbers.unknown(line, known).filter { it.length < 4 || it !in inNotes }
            if (wrong.isEmpty()) line else {
                val own = Numbers.original(line, known)?.replace(asking, "")
                Log.w(TAG, "The numbers $wrong are not from the user. \"$line\" becomes \"$own\"")
                // Several lines can come from one sentence of the user, which is then there once.
                if (own != null) own.takeIf(used::add) else fail("The numbers ${wrong.joinToString()} are not in the user's message. Call this again with $MESSAGE_TOKEN as the text")
            }
        }.joinToString("\n")
    }

    /** A title without the numbers that the user never gave. */
    private fun title(text: String, instead: String): String =
        if (Numbers.unknown(text, known).none { it.length < 4 || it !in inNotes }) text
        else text.replace(Regex("\\d+"), "").replace(Regex("\\s{2,}"), " ").trim().ifEmpty { instead }

    /** Called with the calls that the model still wanted to make when its rounds were over. */
    fun giveUp(calls: List<ToolRequest>) {
        for (call in calls) if (call.name !in kind.blocked) textToSave(call.name, call.args)?.let {
            if (it !in _refused) _refused += it
            gaveUp = true
        }
    }

    /** The message also asked for a change, which is only possible in a message of its own. */
    var notChanged = false
        private set

    var gaveUp = false
        private set

    private fun textToSave(name: String, args: Map<String, Any?>): String? =
        if (name in SAVING && args.int("note_id")?.toLong() != WithInstructions.ID) args["text"]?.toString()?.replace(MESSAGE_TOKEN, userMessage)?.oneLine()?.takeIf { it.isNotEmpty() } else null

    /** Makes the calendar entry without the model, only if the message leaves no doubt about the day. */
    private fun scheduleAsIs(): Boolean {
        val names = DateCheck.namesDay(userMessage)
        val time = DateCheck.clockTime(userMessage)
        val repeats = Repeat.isAsked(userMessage)
        val day = DateCheck.day(userMessage, today) ?: today.takeIf { !names && time != null || repeats }
        val request = userMessage.oneLine()
        val event = when {
            day == null || DateCheck.namesTime(userMessage) && time == null -> return false
            refusedEvent.isNotEmpty() -> refusedEvent
            !DateCheck.asksReminder(userMessage) -> return false // "kal 5 baje" can also be yesterday.
            else -> request.replace(asking, "").ifBlank { request }.let { mapOf("text" to it, "title" to it, "remind" to true) }
        }
        return try {
            makeEvent(event + (if (repeats && DateCheck.day(userMessage, today) == null) emptyMap() else mapOf("date" to "$day")) + if (time != null) mapOf("time" to time) else emptyMap())
            _refused.clear()
            wrote = true
            true
        } catch (e: ToolInputException) {
            Log.w(TAG, "The app could not make the entry either: ${e.message}")
            false
        }
    }

    /** Saves the message as it is, when the model could not. No other rule may stand in the way of that. */
    fun saveAsIs() {
        Log.w(TAG, "The app saves the message itself. Refused before: $refusedEvent $_refused")
        if (agenda != null && (DateCheck.namesDay(userMessage) || DateCheck.asksReminder(userMessage))) {
            if (scheduleAsIs()) return
            // The user expects an entry, so the reply says that there is none.
            notScheduled = true
        }
        create(userMessage.oneLine().split(" ").take(5).joinToString(" "), MESSAGE_TOKEN)
        failedToWrite = false
        _refused.clear()
        wrote = true
    }

    fun run(name: String, args: Map<String, Any?>): Map<String, Any?> = try {
        val toInstructions = name == "append_to_note" && args.int("note_id")?.toLong() == WithInstructions.ID
        if (name in kind.blocked && name in CHANGING) notChanged = true
        if (name in kind.blocked || kind == Kind.RULE && name == "append_to_note" && !toInstructions) {
            fail("Not allowed, because this message is ${kind.guidance}")
        }
        val alters = name == "rewrite_instructions" ||
            name in setOf("replace_line", "delete_lines", "delete_note") && args.int("note_id")?.toLong() == WithInstructions.ID
        if (alters && onlyAddsRule) fail("The user only wants to add a rule. Use add_instruction and leave the others as they are")
        if (agenda != null && name in setOf("create_note", "append_to_note") && !askedForEvent && kind in setOf(Kind.SAVE, Kind.SEVERAL) &&
            (DateCheck.namesDay(args["text"]?.toString().orEmpty()) || (DateCheck.namesTime(userMessage) || Repeat.isAsked(userMessage)) && DateCheck.asksReminder(userMessage) || Repeat.isAsked(userMessage) && DateCheck.namesTime(userMessage)) &&
            // "Milk comes every day" is a fact. With a time or as a reminder, it belongs in the calendar.
            (!Repeat.isAsked(userMessage) || DateCheck.namesTime(userMessage) || DateCheck.asksReminder(userMessage)) && !toInstructions
        ) {
            askedForEvent = true
            fail("This names a day or time. If it happens or is due then, use save_event instead. The app finds out the day and time by itself. If not, call $name again")
        }
        when (name) {
            "save_event" -> once(name, args) { saveEvent(args) }
            "find_events" -> findEvents(args)
            "change_event" -> changeEvent(event(args), args)
            "cancel_event" -> cancelEvent(event(args))
            "search_notes" -> search(args.text("query", allowBlank = true))
            "read_note" -> read(note(args), args.int("start_line") ?: 1)
            "create_note" -> once(name, args) { create(title(args.text("title"), "Note"), exact(args.text("text"))) }
            "append_to_note" -> once(name, args) {
                note(args).let { if (it.id == WithInstructions.ID) instruct(rule(args.text("text"))) else append(it, exact(args.text("text"))) }
            }
            "add_instruction" -> once(name, args) { instruct(rule(args.text("rule"))) }
            "rewrite_instructions" -> rewriteInstructions(args.text("text"))
            "replace_line" -> replaceLine(note(args), args)
            "delete_lines" -> deleteLines(note(args), args.ints("lines"))
            "rename_note" -> renameNote(note(args), args.text("new_title").oneLine())
            "delete_note" -> note(args).let {
                if (it.id == WithInstructions.ID) deleteLines(it, it.lines.indices.map { i -> i + 1 })
                else propose(Change.DeleteNote(it.id, it.title, it.body), entriesOf(it.lines))
            }
            else -> fail("There is no tool called $name")
        }.also {
            if (name !in READING) wrote = true
            textToSave(name, args)?.let { "${args["title"] ?: ""} $it" }?.let { saved -> _refused.removeAll { NoteSearch.covered(it, saved) >= 0.5 || NoteSearch.covered(saved, it) >= 0.5 } }
        }
    } catch (e: ToolInputException) {
        failed(name, args, e.message)
    } catch (e: java.io.IOException) {
        Log.w(TAG, "$name could not write", e)
        failed(name, args, e.message)
    } catch (e: RuntimeException) {
        if (agenda == null) throw e
        Log.e(TAG, "$name failed", e)
        failed(name, args, "The calendar can't be reached right now") // It is another app, which can fail in its own ways.
    }

    private fun failed(name: String, args: Map<String, Any?>, why: String?): Map<String, Any?> {
        if (name !in READING) failedToWrite = true
        if (name !in kind.blocked) textToSave(name, args)?.let { if (it !in _refused) _refused += it }
        return mapOf("error" to why)
    }

    // Calendar

    /** The model often leaves details out when it repeats a refused call, so the first ones still count. */
    private fun saveEvent(given: Map<String, Any?>): Map<String, Any?> {
        // Only for the same event, or the haircut would get the time of the lunch.
        val same = refusedEvent["title"] == null || given["title"] == null || NoteSearch.tokens("${refusedEvent["title"]}") == NoteSearch.tokens("${given["title"]}")
        val args = if (same) refusedEvent + given else given
        refusedEvent = args
        return makeEvent(args).also { refusedEvent = emptyMap() }
    }

    private fun makeEvent(args: Map<String, Any?>): Map<String, Any?> {
        val calendar = agenda ?: fail("There is no calendar")
        val title = title(args.text("title").oneLine().take(80), "Event")
        val text = exact(args.text("text")).replace(MESSAGE_TOKEN, userMessage).replace("\r\n", "\n").trim()
        // A long message stays as it is, below a line with the event.
        val long = text.takeIf { MESSAGE_TOKEN in args.text("text") && ('\n' in it || it.length > 200) }
        val words = EventLine.words(if (long == null) text.oneLine() else title)
        val remind = args["remind"]?.toString().equals("true", ignoreCase = true) && DateCheck.asksReminder(userMessage)
        // With several events in one message, what is said about one does not hold for the others.
        val own = if (DateCheck.times(userMessage) > 1) text else userMessage
        val repeating = Repeat.isAsked(own)
        // "Every Tuesday and Thursday" names two days, and the rule takes care of them.
        val date = date(args, check = !repeating)
        val clock = time(args, "time") ?: if (remind) time(mapOf("time" to DateCheck.clockTime(userMessage)), "time") else null
        if (date == null && clock == null && args["unsure"] != true && !repeating) fail("The message gives no day or time for this. Save it with create_note or append_to_note")
        // A reminder needs a time to alert at. The card shows which one it got.
        val nextHour = now.truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1)
        val asked = if (repeating) Repeat.read(own, date, today) else null
        val rule = asked?.repeat
        // Without a time, only a reminder or a yearly day is clear enough to come back in the calendar.
        val vague = rule != null && clock == null && !remind && rule.unit != Repeat.Unit.YEAR && !calendarNamed.containsMatchIn(userMessage)
        val begins = if (rule == null || vague) null else {
            val from = asked.from ?: date?.takeIf { rule.unit == Repeat.Unit.YEAR || rule.unit == Repeat.Unit.DAY && it > today && DateCheck.saysTomorrow(own) } ?: today
            rule.first(from, clock ?: if (remind) LocalTime.of(9, 0) else LocalTime.MIDNIGHT, now)
        }
        val start = when {
            begins != null -> begins
            clock != null -> DateCheck.moment(date, clock, userMessage, now)
            !remind -> (date ?: today).atStartOfDay()
            else -> if ((date ?: today) == today && now.hour >= 9) nextHour else (date ?: today).atTime(9, 0)
        }
        val time = start.toLocalTime().takeIf { clock != null || remind }
        // The text goes in the note in any case. Asking the model again would not make the day any clearer.
        val reason = when {
            asked?.problem != null -> asked.problem
            vague -> "No time was given, so this is only in your notes. To repeat it in the calendar, say for example \"remind me every Monday at 8\"."
            rule != null && begins == null -> "Its last day comes before the first one, so this is only in your notes."
            args["unsure"] == true && rule == null -> "I am not sure which day you mean, so this is only in your notes. Say the date to get a calendar entry."
            rule == null && DateCheck.isPast(own) || (if (time == null) start.plusDays(1) else start) <= now -> "That time has passed, so this is only in your notes."
            else -> null
        }
        val end = when {
            time == null -> start.plusDays(1)
            remind -> start.plusMinutes(15)
            else -> args.text("end_time", allowBlank = true).let(DateCheck::parseTime)?.let { endAfter(start, it) } ?: start.plusHours(1)
        }
        // The first time may be very near, but the alert is for all the others too.
        val alert = Entry.alertFor(start, allDay = time == null, reminder = remind, if (rule == null) now else start.minusDays(2))
        val found = if (reason != null) null else try {
            calendar.between(start, start.plusMinutes(1))
        } catch (_: RuntimeException) {
            emptyList() // Then adding will fail too, and the text goes in the note.
        }.find { it.own && it.start == start && NoteSearch.tokens(it.title) == NoteSearch.tokens(title) }
        // One day of a series belongs to all the others, so no line is tied to it.
        val whole = found?.let { calendar.get(it.id) }
        val equal = rule != null && whole?.rule?.sameAs(rule) == true
        val series = found != null && rule == null && (found.repeats || whole?.repeats != false)
        val same = if (rule != null) whole.takeIf { equal } else found.takeIf { !series }
        if (same != null && same.id in madeNow) return mapOf("status" to "already saved")
        val place = same?.let(::lineOf)
        val known = place != null && if (long == null) NoteSearch.tokens(EventLine.words(place.second.text)).containsAll(NoteSearch.tokens(words)) else long in place.first.body
        if (place != null && known && recordingUsed) {
            onCard(Card.Duplicate(newId(), place.first.id, place.first.title, place.second.text))
            return mapOf("status" to "Nothing was added, because the calendar and the note already have exactly this")
        }
        // The entry is there, but the user has said something new about it, which goes in the note.
        val wanted = Entry(0, title, start, end, time == null, args.text("place", allowBlank = true).oneLine().takeIf { Numbers.unknown(it, this.known).isEmpty() }.orEmpty(), reminder = remind, alertMinutes = alert, repeats = rule != null, rule = rule)
        val entry = same ?: if (series || reason != null) null else try {
            calendar.add(wanted)
        } catch (e: Exception) {
            Log.e(TAG, "The calendar refused the entry", e)
            null
        }
        if (reason != null) notScheduledYet[title] = reason else if (entry == null && !series) calendarFailed = true
        if (same == null) entry?.let { madeNow += it.id }
        val line = if (entry == null || place != null) Dates.pin(words, today) else EventLine.of(words, entry)
        val body = withRecording(if (long == null) line else "$line\n$long")
        val named = args.text("note", allowBlank = true).oneLine().replace(Regex("^\\[note \\d+] ?"), "").take(80)
        val name = named.takeIf { NoteSearch.tokens(it).isNotEmpty() && !it.equals(WithInstructions.TITLE, ignoreCase = true) } ?: REMINDERS
        val (note, created) = try {
            (place?.first ?: notes.all().firstOrNull { NoteSearch.tokens(it.title) == NoteSearch.tokens(name) })
                ?.let { (notes.append(it.id, body) ?: fail("That note no longer exists")) to false } ?: (notes.create(name, body) to true)
        } catch (e: Exception) {
            if (same == null) entry?.let(calendar::takeBack)
            throw e
        }
        if (!recordingUsed) photoNote = note.id
        recordingUsed = true
        addedNow += body.lines()
        failedToWrite = false
        if (entry != null && place == null) links?.put(EventLink(entry.id, note.id, line, entry.title, entry.start, entry.allDay))
        onCard(Card.Added(newId(), note.id, note.title, body, created, entry = entry.takeIf { same == null }))
        if (entry == null && reason == null && !series) onCard(Card.Unscheduled(newId(), wanted, note.id, note.title, line, words))
        return if (same != null || series) mapOf("status" to "Saved in the note. The calendar had this event already", "note_id" to note.id)
        else if (reason != null) mapOf("status" to "Saved in the note only", "tell the user" to reason, "note_id" to note.id)
        else if (entry == null) mapOf("status" to "Saved in the note, but the calendar entry could not be made", "note_id" to note.id)
        else mapOf("status" to "Saved in the note and the calendar", "when" to entry.whenText, "event_id" to entry.id, "note_id" to note.id) +
            if (rule == null && DateCheck.maybeRepeats(userMessage)) mapOf("tell the user" to "This is one entry, for this day only") else emptyMap()
    }

    /** The next moment after [start] with this time on the clock. "9 to 6" ends in the evening, "10 pm to 2" in the night. */
    private fun endAfter(start: LocalDateTime, end: LocalTime): LocalDateTime {
        val times = if (end.hour < 12 && (start.hour < 12 || !DateCheck.namesMorning(userMessage))) listOf(end, end.plusHours(12)) else listOf(end)
        return listOf(start.toLocalDate(), start.toLocalDate().plusDays(1)).flatMap { day -> times.map(day::atTime) }.filter { it > start }.min()
    }

    private fun findEvents(args: Map<String, Any?>): Map<String, Any?> {
        val calendar = agenda ?: fail("There is no calendar")
        val from = DateCheck.parseDate(args.text("from")) ?: fail("from must be YYYY-MM-DD")
        val to = DateCheck.parseDate(args.text("to")) ?: fail("to must be YYYY-MM-DD")
        val found = calendar.between(from.atStartOfDay(), maxOf(from, to).plusDays(1).atStartOfDay())
        if (found.isEmpty()) return mapOf("result" to "Nothing in the calendar on these days")
        return mapOf("result" to found.take(25).joinToString("\n") { it.forModel } + if (found.size > 25) "\n(${found.size - 25} more. Ask for fewer days)" else "")
    }

    private fun changeEvent(before: Entry, args: Map<String, Any?>): Map<String, Any?> {
        if (before.repeats) fail("A repeating event can be moved only in the calendar app. Here the user can only delete it and add a new one. Tell the user")
        val done = args["done"]?.toString().equals("true", ignoreCase = true)
        val date = date(args, check = false) ?: before.start.toLocalDate()
        // "Move the Tuesday dentist" names the old day. If the old day is not the one named, the new one should be.
        if (!done && date !in doubtedDates && DateCheck.problem(before.start.toLocalDate(), userMessage, today) != null) {
            DateCheck.problem(date, userMessage, today)?.let {
                doubtedDates += date
                fail(it)
            }
        }
        val time = time(args, "time", before)
        if (args["unsure"] == true) fail("It is not clear which day the user means. Ask for the date")
        val start = date.atTime(time ?: before.start.toLocalTime())
        val allDay = before.allDay && time == null
        val length = if (before.allDay && !allDay) java.time.Duration.ofHours(1) else java.time.Duration.between(before.start, before.end)
        val title = args.text("title", allowBlank = true).oneLine().take(80).ifEmpty { before.title }.takeIf { Numbers.unknown(it, known + before.title).isEmpty() } ?: before.title
        val after = before.copy(
            title = if (done && !title.startsWith(Entry.DONE)) Entry.DONE + title else title,
            start = start, end = start + length, allDay = allDay,
        )
        if (after.start != before.start && after.end <= now && !askedAboutPast) {
            askedAboutPast = true
            fail("${after.whenText} has passed. Ask the user which day and time they mean")
        }
        if (after.sameAs(before)) fail("Nothing would change. If the user gave no new day, time or title, ask for it")
        val place = lineOf(before) ?: return propose(Change.EventOnly(before.id, before.title), listOf(EntryChange(before, after)))
        val old = EventLine.words(place.second.text)
        val given = EventLine.words(args.text("text", allowBlank = true).replace(MESSAGE_TOKEN, "").oneLine())
            .takeIf { Numbers.unknown(it, known + old + after.forModel).isEmpty() }.orEmpty()
        if (given.isEmpty() && !askedForWords && after.start != before.start && (DateCheck.namesDay(old) || DateCheck.namesTime(old))) {
            askedForWords = true
            fail("The note says \"$old\". Call change_event again, also with text: that whole line, with the new day or time")
        }
        val words = given.ifEmpty { old }.let { if (done && !it.startsWith(Entry.DONE)) Entry.DONE + it else it }
        return propose(
            Change.ReplaceLine(place.first.id, place.first.title, place.second, EventLine.of(words, after)), listOf(EntryChange(before, after)),
        )
    }

    private fun cancelEvent(before: Entry): Map<String, Any?> {
        val change = lineOf(before)?.let { (note, line) -> Change.DeleteLines(note.id, note.title, listOf(line)) }
            ?: Change.EventOnly(before.id, before.title)
        return propose(change, listOf(EntryChange(before, null))) +
            if (before.rule != null) mapOf("tell the user" to "This deletes all its days. A single day can only be deleted in the calendar app") else emptyMap()
    }

    /** An event that the model may suggest to change. */
    private fun event(args: Map<String, Any?>): Entry {
        val id = args.int("event_id") ?: fail("event_id is missing")
        val entry = agenda?.get(id.toLong()) ?: fail("There is no event $id. Use find_events to find the right one")
        if (!entry.own) fail("That event is in the calendar ${entry.calendar}, which this app only reads. Tell the user to change it in the calendar app")
        if (!entry.removable) fail("This repeating event can only be changed in the calendar app. Tell the user")
        return entry
    }

    private fun lineOf(entry: Entry): Pair<Note, LineRef>? = links?.all()?.find { it.event == entry.id }?.let { EventLine.find(it, notes) }

    /** The coming entries that belong to [lines]. Past ones stay in the calendar when their line is deleted. */
    private fun entriesOf(lines: List<String>): List<EntryChange> {
        val calendar = agenda ?: return emptyList()
        return links?.all().orEmpty().filter { it.line in lines }.mapNotNull { calendar.get(it.event) }
            .filter { (it.end > now || it.rule != null) && it.removable }.map { EntryChange(it, null) }
    }

    /** With [check], each date that does not fit the message is doubted once. The model may insist, because this can be wrong too. */
    private fun date(args: Map<String, Any?>, check: Boolean = true): LocalDate? {
        val text = args.text("date", allowBlank = true).ifBlank { return null }
        val date = DateCheck.parseDate(text) ?: fail("date must be YYYY-MM-DD")
        if (check && date !in doubtedDates) DateCheck.problem(date, userMessage, today)?.let {
            doubtedDates += date
            fail(it)
        }
        return date
    }

    private fun time(args: Map<String, Any?>, key: String, before: Entry? = null): LocalTime? {
        val text = args.text(key, allowBlank = true).ifBlank { return null }
        val time = DateCheck.parseTime(text) ?: fail("$key must be HH:MM")
        // "04:30" says which half of the day it is, and an early flight is still early after a change. Left to itself, the model puts a dentist at 5:30 in the morning.
        val early = before != null && !before.allDay && before.start.hour < 6
        return if (early || DateCheck.namesHalf(userMessage)) time else DateCheck.daytime(time, userMessage)
    }

    // Notes

    private fun search(query: String): Map<String, Any?> {
        val all = notes.all()
        if (query.isBlank()) {
            return mapOf("total" to all.size, "titles" to all.take(if (room == Room.SMALL) 30 else 60).map { "[note ${it.id}] ${it.title}" })
        }
        val found = NoteSearch.search(all, query, 5)
        if (found.isEmpty()) return mapOf("result" to "No notes match.")
        return mapOf("result" to NoteFormat.block(found, minOf(2000, room.read)))
    }

    private fun read(note: Note, start: Int): Map<String, Any?> =
        mapOf("result" to NoteFormat.note(note, room.read, start.coerceAtLeast(1)))

    /** Creating a note that exists already means adding to it, not starting a second one. */
    private fun create(title: String, text: String): Map<String, Any?> {
        val wanted = NoteSearch.tokens(title)
        notes.all().firstOrNull { wanted.isNotEmpty() && NoteSearch.tokens(it.title) == wanted }?.let { return append(it, text) }
        val saved = Similar.lines(notes.all())
        val fresh = withoutDuplicates(expand(text), saved, null) ?: return nothingNew()
        val body = withRecording(fresh)
        val note = notes.create(title.oneLine().take(80), body)
        if (!recordingUsed) photoNote = note.id
        recordingUsed = true
        addedNow += fresh.lines()
        onCard(Card.Added(newId(), note.id, note.title, body, createdNote = true))
        askAboutSimilar(fresh, body, note.id, saved)
        return mapOf("status" to "saved", "note_id" to note.id)
    }

    private fun append(note: Note, text: String): Map<String, Any?> {
        val saved = Similar.lines(notes.all())
        val fresh = withoutDuplicates(expand(text), saved, note.id) ?: return nothingNew()
        val body = withRecording(fresh)
        notes.append(note.id, body) ?: fail("That note no longer exists")
        if (!recordingUsed) photoNote = note.id
        recordingUsed = true
        addedNow += fresh.lines()
        onCard(Card.Added(newId(), note.id, note.title, body, createdNote = false))
        askAboutSimilar(fresh, body, note.id, saved)
        return mapOf("status" to "saved", "note_id" to note.id)
    }

    private fun nothingNew() = mapOf("status" to "Nothing was added, because the notes already have exactly this. The app has told the user where.")

    /** Leaves out lines that are saved already, and shows the user which. Null if nothing is left. */
    private fun withoutDuplicates(text: String, saved: List<Similar.Match>, target: Long?): String? {
        val lines = text.split("\n")
        if (lines.size > 40) return text
        val found = lines.associateWith { Similar.exact(it, saved, target) }.filterValues { it != null }
        // The model repeated itself. Nothing to tell the user.
        if (lines.all { it.isBlank() || it in found && it in addedNow }) return null
        val rest = lines.filter { it !in found }
        // Taking single lines out of running text would damage it, so that is done only for lists.
        if (found.isEmpty() || rest.any { it.isNotBlank() } && lines.any { it.length > 80 }) return text
        found.entries.filter { it.key !in addedNow }.groupBy({ it.value!!.note }, { it.key }).forEach { (note, same) ->
            onCard(Card.Duplicate(newId(), note.id, note.title, same.joinToString("\n")))
        }
        return rest.takeIf { it.any(String::isNotBlank) }?.joinToString("\n")?.trim('\n')
    }

    /** The new text is saved in any case. This only offers to let it replace an older line like it. */
    private fun askAboutSimilar(fresh: String, body: String, noteId: Long, saved: List<Similar.Match>) {
        val lines = fresh.split("\n")
        if (lines.size > 10) return
        val claimed = proposed.flatMap { c ->
            when (c) {
                is Change.ReplaceLine -> listOf(c.noteId to c.old.text)
                is Change.DeleteLines -> c.lines.map { c.noteId to it.text }
                else -> emptyList()
            }
        }.toMutableSet()
        // A line with a calendar entry is changed only together with it.
        val free = saved.filter { !EventLine.hasEntry(it.line.text) }
        lines.mapNotNull { line -> Similar.find(line, free, meaning)?.let { line to it } }.take(3).forEach { (line, match) ->
            if (!claimed.add(match.note.id to match.line.text)) return@forEach
            // A recording belongs to the text above it and moves with it.
            val new = if (lines.size == 1) body else line
            onCard(Card.Similar(newId(), match.note.id, match.note.title, match.line, noteId, new))
        }
    }

    private fun withRecording(text: String) = if (recordingUsed) text else "$text\n$recording"

    /** A rule holds for every later message, so it must come from the user, and not from the text of a note or an event. */
    private fun rule(text: String): String {
        if (kind != Kind.RULE && NoteSearch.covered(text, userMessage) < 0.5) fail("The user did not ask for this rule")
        return exact(text)
    }

    private fun plain(sentence: String) = sentence.trim().trimEnd('.', '!').lowercase()

    private fun instruct(rule: String): Map<String, Any?> {
        val current = notes.get(WithInstructions.ID) ?: fail("Instructions are not available")
        // The model sometimes repeats the rules that exist and puts the new one after them.
        val existing = current.lines.flatMap(NoteSearch::sentences).map(::plain).toSet()
        val line = NoteSearch.sentences(rule.oneLine()).filter { plain(it) !in existing }.joinToString(" ")
        if (line.isEmpty()) {
            return (if (onlyAddsRule) null else endRule(current, userMessage)) ?: mapOf("status" to "This instruction is already there")
        }
        // "Stop doing that" ends the rule that says so. A second, opposite rule would only confuse the model.
        if (!onlyAddsRule) endRule(current, line)?.let { return it }
        if (current.body.length + line.length + 1 > WithInstructions.MAX_CHARS) {
            fail("There is no room for more instructions. Tell the user to shorten them first")
        }
        notes.append(current.id, line)
        onCard(Card.Added(newId(), current.id, current.title, line, createdNote = false))
        return mapOf("status" to "The instruction is saved and applies from the next message")
    }

    /**
     * If [request] is "stop doing that", proposes removing the one rule that says so. In a paragraph the
     * other sentences stay. The model is not trusted with this, because it may leave the rule in.
     */
    private fun endRule(current: Note, request: String): Map<String, Any?>? {
        if (!ending.containsMatchIn(request)) return null
        val (at, rule) = current.lines
            .flatMapIndexed { i, line -> NoteSearch.sentences(line).map { i to it } }
            .filter { (_, rule) -> !ending.containsMatchIn(rule) }
            .maxByOrNull { (_, rule) -> NoteSearch.covered(request, rule) }
            ?.takeIf { (_, rule) -> NoteSearch.covered(request, rule) >= 0.75 } ?: return null
        val rest = NoteSearch.sentences(current.lines[at]) - rule
        return if (rest.isEmpty()) deleteLines(current, listOf(at + 1))
        else propose(Change.ReplaceLine(current.id, current.title, LineRef(at + 1, current.lines[at]), rest.joinToString(" ")))
    }

    private fun rewriteInstructions(text: String): Map<String, Any?> {
        val current = notes.get(WithInstructions.ID) ?: fail("Instructions are not available")
        // The model copies the line numbers that it was shown, as in "1| Answer in English".
        val new = WithInstructions.clean(text.replace(Regex("(?m)^\\s*\\d+\\| ?"), ""))
        if (current.body.isEmpty()) fail("There are no instructions yet")
        if (new.isEmpty() || new == current.body) fail("The new text is the same as the current one")
        if (new.length > WithInstructions.MAX_CHARS) fail("The text is too long. Write it in under ${WithInstructions.MAX_CHARS} characters")
        Numbers.unknown(new, known + current.body).let { if (it.isNotEmpty()) fail("The numbers ${it.joinToString()} are not in the rules. Copy them digit by digit") }
        // The model gets one more try. After that the user decides, with the same list on the card.
        val lost = NoteSearch.maybeLost(current.body, new)
        if (lost.isNotEmpty() && !askedForAll) {
            askedForAll = true
            fail("These rules are missing. Call rewrite_instructions again with every rule, also these: ${lost.joinToString(" ")}")
        }
        failedToWrite = false
        return propose(Change.RewriteInstructions(current.body, new))
    }

    private fun replaceLine(note: Note, args: Map<String, Any?>): Map<String, Any?> {
        if (note.id == WithInstructions.ID) endRule(note, userMessage)?.let { return it }
        val old = line(note, args.int("line") ?: fail("line is missing"))
        links?.all()?.find { it.line == old.text }?.let { link ->
            if (agenda?.get(link.event) != null) fail("This line belongs to [event ${link.event}]. Use change_event, which changes both")
        }
        val text = args.text("new_text").oneLine()
        val wrong = Numbers.unknown(text, known + old.text)
        if (wrong.isNotEmpty()) fail("The numbers ${wrong.joinToString()} are neither in the user's message nor in the line. Copy them digit by digit")
        val new = if (note.id == WithInstructions.ID) text else Dates.pin(text, today)
        if (new == old.text) fail("The new text is the same as the current line")
        return propose(Change.ReplaceLine(note.id, note.title, old, new))
    }

    private fun deleteLines(note: Note, numbers: List<Int>): Map<String, Any?> {
        if (numbers.isEmpty()) fail("lines is empty")
        val lines = numbers.distinct().sorted().map { line(note, it) }
        return propose(Change.DeleteLines(note.id, note.title, lines), entriesOf(lines.map { it.text }))
    }

    private fun renameNote(note: Note, title: String): Map<String, Any?> {
        if (note.id == WithInstructions.ID) fail("The instructions can't be renamed")
        if (title == note.title) fail("The note already has that title")
        Numbers.unknown(title, known + note.title).let { if (it.isNotEmpty()) fail("The numbers ${it.joinToString()} are not from the user. Copy them digit by digit") }
        val linking = notes.all().count { it.id != note.id && note.title.lowercase() in Consolidation.links(it.body) }
        return propose(
            Change.RenameNote(note.id, note.title, title.take(80)),
            reason = when (linking) { 0 -> ""; 1 -> "1 other note links to it. That link will still have the old title."; else -> "$linking other notes link to it. Those links will still have the old title." },
        )
    }

    private fun propose(change: Change, calendar: List<EntryChange> = emptyList(), reason: String = ""): Map<String, Any?> {
        failedToWrite = false
        // Moving and cancelling look the same without a line in a note, so there the calendar part counts.
        if (if (change is Change.EventOnly) proposedEvents.add(calendar) else proposed.add(change)) onCard(Card.Proposal(newId(), change, calendar = calendar, reason = reason))
        return mapOf(
            "status" to "NOT done yet. The app is now showing the user this change with Confirm and Cancel buttons.",
        )
    }

    /** Small models sometimes repeat a call; the same text must not be added twice for one message. */
    private fun once(name: String, args: Map<String, Any?>, block: () -> Map<String, Any?>): Map<String, Any?> {
        if ((name to args) in done) return mapOf("status" to "already saved")
        return block().also { done += name to args }
    }

    /** A message saved word for word stays that way. Other text gets dates for words like "tomorrow". */
    private fun expand(text: String): String =
        (if (MESSAGE_TOKEN in text) text.replace(MESSAGE_TOKEN, userMessage) else Dates.pin(text, today))
            .replace("\r\n", "\n").trim('\n', ' ')
            .ifEmpty { fail("text is empty") }

    private fun note(args: Map<String, Any?>): Note {
        val id = args.int("note_id") ?: fail("note_id is missing")
        return notes.get(id.toLong()) ?: fail("There is no note $id. Use search_notes to find the right one")
    }

    private fun line(note: Note, number: Int): LineRef =
        note.lines.getOrNull(number - 1)?.let { LineRef(number, it) }
            ?: fail("Note ${note.id} has lines 1 to ${note.lines.size}. Use read_note to check")

    companion object {
        /** The model writes this instead of retyping a long message, so long text is saved verbatim. */
        private val CHANGING = setOf("replace_line", "delete_lines", "delete_note", "rename_note", "change_event", "cancel_event")
        private val calendarNamed = Regex("(?i)\\bcalend[ae]r\\b|कैलेंडर")
        const val MESSAGE_TOKEN = "\$MESSAGE"
        const val REMINDERS = "Reminders"
        private val SAVING = setOf("create_note", "append_to_note", "save_event")
        private const val TAG = "NoteTools"
        private val request = Regex("(?i)^(please |pls )?(add|save|put|note|write|keep|file|remind)\\b.*\\b(this|to|in|under|note|list|down)\\b|:\\s*$")
        private val asking = Regex("(?i)^(please )?remind me (to |about |that |of )?")
        val READING = setOf("search_notes", "read_note", "find_events")
        private val ending = Regex("(?i)\\b(stop|do not|don'?t|no longer|not any ?more|never|band karo?|mat)\\b")
    }
}

private class ToolInputException(message: String) : Exception(message)

private fun fail(message: String): Nothing = throw ToolInputException(message)

private fun String.oneLine() = replace(Regex("\\s*\\n\\s*"), " ").trim()

private fun Map<String, Any?>.text(key: String, allowBlank: Boolean = false): String {
    val value = this[key]?.toString() ?: ""
    if (value.isBlank() && !allowBlank) fail("$key is missing")
    return value
}

private fun toInt(value: Any?): Int? = when (value) {
    is Number -> value.toDouble().let { d -> d.toInt().takeIf { it.toDouble() == d } }
    is String -> value.trim().toIntOrNull()
    else -> null
}

private fun Map<String, Any?>.int(key: String): Int? = toInt(this[key])

private fun Map<String, Any?>.ints(key: String): List<Int> = when (val value = this[key]) {
    is List<*> -> value.map { toInt(it) ?: fail("$key must be whole numbers") }
    else -> listOfNotNull(toInt(value))
}

/** How notes are shown to the model. */
object NoteFormat {
    fun note(note: Note, maxChars: Int, start: Int = 1): String = buildString {
        append("[note ${note.id}] ${note.title}")
        val lines = note.lines
        for (i in (start - 1) until lines.size) {
            val row = "\n${i + 1}| ${Recordings.describe(lines[i])}"
            if (length + row.length > maxChars) {
                if (i == start - 1) append(row.take((maxChars - length).coerceAtLeast(0)))
                append("\n(cut here; read_note with start_line ${if (i == start - 1) i + 2 else i + 1} shows more)")
                break
            }
            append(row)
        }
    }

    fun block(notes: List<Note>, maxChars: Int): String {
        val each = maxChars / notes.size.coerceAtLeast(1)
        return notes.joinToString("\n\n") { note(it, each) }
    }
}
