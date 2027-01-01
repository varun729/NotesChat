package dev.noteschat.data

import dev.noteschat.core.Agent
import dev.noteschat.core.Card
import dev.noteschat.core.Change
import dev.noteschat.core.Consolidation
import dev.noteschat.core.Entry
import dev.noteschat.core.EntryChange
import dev.noteschat.core.LineRef
import dev.noteschat.core.Log
import dev.noteschat.core.PlannedGroup
import dev.noteschat.core.ProposalStatus
import org.json.JSONArray
import org.json.JSONObject

data class ChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val cards: List<Card>,
    val createdAt: Long,
    /** The model saw nothing of the chat before this message. The chat shows a dotted line above it. */
    val newTask: Boolean = false,
)

/** Whether what [card] did can still be undone. It is too late after three hours, because later work builds on it. */
fun ChatMessage.canUndo(card: Card, now: Long = System.currentTimeMillis()): Boolean = when (card) {
    is Card.Added -> !card.undone && now - createdAt < Card.UNDO_MILLIS
    is Card.Plan -> card.before.isNotEmpty() && now - (if (card.doneAt > 0) card.doneAt else createdAt) < Card.UNDO_MILLIS
    else -> false
}

/**
 * Whether the next message starts a new task. It does unless the user wants the earlier ones in view, or the app has
 * just asked something, because "the blue one" means nothing without its question.
 */
fun startsTask(earlier: List<ChatMessage>, useEarlier: Boolean): Boolean {
    if (useEarlier) return false
    val last = earlier.lastOrNull()?.takeIf { !it.fromUser && it.cards.isEmpty() } ?: return true
    return !last.text.removeSuffix(Agent.NOTHING_DONE).trimEnd().endsWith('?')
}

/** The messages of the task that goes on: those since the last dotted line, but no more than fit. */
fun contextOf(earlier: List<ChatMessage>): List<ChatMessage> =
    earlier.drop(earlier.indexOfLast { it.newTask }.coerceAtLeast(0)).takeLast(4)

/** Stores cards with their message, so an unanswered confirmation is still there after a restart. */
object CardJson {
    fun encode(cards: List<Card>): String = JSONArray().apply { cards.forEach { put(encode(it)) } }.toString()

    fun decode(json: String): List<Card> = decodeAll(json).first

    /** The cards that can be read, and how many can't. */
    fun decodeAll(json: String): Pair<List<Card>, Int> {
        val all = try {
            JSONArray(json).let { a -> (0 until a.length()).map(a::getJSONObject) }
        } catch (e: org.json.JSONException) {
            Log.e("CardJson", "Cards can't be read", e)
            return emptyList<Card>() to 1
        }
        val cards = all.mapNotNull {
            try {
                card(it)
            } catch (e: Exception) { // Such as a kind of card that this version does not know.
                Log.e("CardJson", "A card can't be read", e)
                null
            }
        }
        return cards to all.size - cards.size
    }

    private fun encode(card: Card): JSONObject = when (card) {
        is Card.Added -> JSONObject().put("type", "added").put("id", card.id).put("note", card.noteId)
            .put("title", card.noteTitle).put("text", card.text).put("created", card.createdNote).put("undone", card.undone)
            .put("entry", card.entry?.let(::encode))
        is Card.Plan -> JSONObject().put("type", "plan").put("id", card.id).put("status", card.status.name)
            .put("outcome", card.outcome).put("move", card.move).put("doneAt", card.doneAt).put("before", JSONArray(card.before.map { b ->
                JSONObject().put("keep", b.keep).put("copy", b.copy).put("mark", b.mark)
                    .put("merged", JSONObject(b.merged.mapKeys { it.key.toString() }))
            }))
            .put("groups", JSONArray(card.groups.map { g ->
                JSONObject().put("keep", g.keep).put("title", g.title).put("merge", JSONArray(g.merge))
                    .put("titles", JSONArray(g.mergeTitles)).put("mark", g.mark).put("chosen", g.chosen)
            }))
        is Card.Unscheduled -> JSONObject().put("type", "unscheduled").put("id", card.id).put("note", card.noteId).put("title", card.noteTitle)
            .put("entry", encode(card.entry)).put("line", card.line).put("words", card.words).put("status", card.status.name)
        is Card.Duplicate -> JSONObject().put("type", "duplicate").put("id", card.id).put("note", card.noteId)
            .put("title", card.noteTitle).put("text", card.text).put("status", card.status.name)
        is Card.Similar -> JSONObject().put("type", "similar").put("id", card.id).put("note", card.noteId).put("title", card.noteTitle)
            .put("line", card.old.number).put("old", card.old.text).put("newNote", card.newNoteId).put("new", card.new)
            .put("status", card.status.name)
        is Card.Alarm -> JSONObject().put("type", "alarm").put("id", card.id).put("at", "${card.at}")
            .put("days", JSONArray(card.days.map { it.name })).put("label", card.label).put("status", card.status.name)
        is Card.Recording -> JSONObject().put("type", "recording").put("id", card.id)
            .put("names", JSONArray(card.names)).put("status", card.status.name)
        is Card.Proposal -> encode(card.change).put("id", card.id).put("status", card.status.name).put("reason", card.reason)
            .put("calendar", JSONArray(card.calendar.map { JSONObject().put("before", encode(it.before)).put("after", it.after?.let(::encode)) }))
    }

    private fun encode(e: Entry): JSONObject = JSONObject().put("id", e.id).put("title", e.title).put("start", Entry.store(e.start, e.allDay)).put("end", Entry.store(e.end, e.allDay))
        .put("allDay", e.allDay).put("place", e.place).put("reminder", e.reminder).put("alert", e.alertMinutes).put("rule", e.rule?.rule(e.allDay))

    private fun entry(o: JSONObject) = Entry(
        o.getLong("id"), o.getString("title"), Entry.restore(o.getString("start")), Entry.restore(o.getString("end")),
        o.getBoolean("allDay"), o.getString("place"), reminder = o.getBoolean("reminder"), alertMinutes = if (o.has("alert")) o.getInt("alert") else null,
    ).let { e -> if (o.has("rule")) e.copy(repeats = true, rule = dev.noteschat.core.Repeat.parse(o.getString("rule"))) else e }

    private fun encode(change: Change): JSONObject {
        val json = JSONObject().put("note", change.noteId).put("title", change.noteTitle)
        return when (change) {
            is Change.ReplaceLine -> json.put("type", "replace").put("line", change.old.number)
                .put("old", change.old.text).put("new", change.new)
            is Change.DeleteLines -> json.put("type", "lines").put("lines", JSONArray().apply {
                change.lines.forEach { put(JSONObject().put("n", it.number).put("t", it.text)) }
            })
            is Change.RenameNote -> json.put("type", "rename").put("new", change.newTitle)
            is Change.RewriteInstructions -> json.put("type", "rules").put("old", change.old).put("new", change.new)
            is Change.EventOnly -> json.put("type", "event").put("event", change.event)
            is Change.DeleteNote -> json.put("type", "note").put("body", change.body)
        }
    }

    private fun card(o: JSONObject): Card {
        val id = o.getString("id")
        if (o.getString("type") == "plan") {
            val groups = o.getJSONArray("groups")
            return Card.Plan(
                id,
                (0 until groups.length()).map { i ->
                    val g = groups.getJSONObject(i)
                    val merge = g.getJSONArray("merge")
                    val titles = g.getJSONArray("titles")
                    PlannedGroup(
                        g.getLong("keep"), g.getString("title"), (0 until merge.length()).map(merge::getLong),
                        (0 until titles.length()).map(titles::getString), g.getInt("mark"), g.getBoolean("chosen"),
                    )
                },
                ProposalStatus.valueOf(o.getString("status")), o.getString("outcome"), (o.optJSONArray("before") ?: JSONArray()).let { all ->
                    (0 until all.length()).map { i ->
                        val b = all.getJSONObject(i)
                        val merged = b.getJSONObject("merged")
                        Consolidation.Before(b.getLong("keep"), b.getString("copy"), b.getInt("mark"), merged.keys().asSequence().associate { it.toLong() to merged.getString(it) })
                    }
                },
                o.optInt("move"),
                o.optLong("doneAt"),
            )
        }
        if (o.getString("type") == "recording") {
            val names = o.getJSONArray("names").let { a -> (0 until a.length()).map(a::getString) }
            return Card.Recording(id, names, ProposalStatus.valueOf(o.getString("status")))
        }
        if (o.getString("type") == "alarm") {
            val days = o.getJSONArray("days").let { a -> (0 until a.length()).map { java.time.DayOfWeek.valueOf(a.getString(it)) } }
            return Card.Alarm(id, java.time.LocalDateTime.parse(o.getString("at")), days, o.getString("label"), ProposalStatus.valueOf(o.getString("status")))
        }
        val note = o.getLong("note")
        val title = o.getString("title")
        val change = when (val type = o.getString("type")) {
            "added" -> return Card.Added(id, note, title, o.getString("text"), o.getBoolean("created"), o.getBoolean("undone"), o.optJSONObject("entry")?.let(::entry))
            "unscheduled" -> return Card.Unscheduled(id, entry(o.getJSONObject("entry")), note, title, o.getString("line"), o.getString("words"), ProposalStatus.valueOf(o.getString("status")))
            "duplicate" -> return Card.Duplicate(id, note, title, o.getString("text"), ProposalStatus.valueOf(o.getString("status")))
            "similar" -> return Card.Similar(
                id, note, title, LineRef(o.getInt("line"), o.getString("old")), o.getLong("newNote"), o.getString("new"),
                ProposalStatus.valueOf(o.getString("status")),
            )
            "replace" -> Change.ReplaceLine(note, title, LineRef(o.getInt("line"), o.getString("old")), o.getString("new"))
            "lines" -> Change.DeleteLines(note, title, o.getJSONArray("lines").let { a ->
                (0 until a.length()).map { i -> a.getJSONObject(i).let { LineRef(it.getInt("n"), it.getString("t")) } }
            })
            "rules" -> Change.RewriteInstructions(o.getString("old"), o.getString("new"))
            "rename" -> Change.RenameNote(note, title, o.getString("new"))
            "event" -> Change.EventOnly(o.getLong("event"), title)
            "note" -> Change.DeleteNote(note, title, o.getString("body"))
            else -> error("Unknown card type $type")
        }
        val calendar = o.optJSONArray("calendar") ?: JSONArray()
        return Card.Proposal(
            id, change, ProposalStatus.valueOf(o.getString("status")),
            (0 until calendar.length()).map { i ->
                calendar.getJSONObject(i).let { EntryChange(entry(it.getJSONObject("before")), it.optJSONObject("after")?.let(::entry)) }
            },
            o.optString("reason"),
        )
    }
}
