package dev.noteschat.data

import dev.noteschat.core.Card
import dev.noteschat.core.Change
import dev.noteschat.core.LineRef
import dev.noteschat.core.ProposalStatus
import org.json.JSONArray
import org.json.JSONObject

data class ChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val cards: List<Card>,
    val createdAt: Long,
)

/** Stores cards with their message, so an unanswered confirmation is still there after a restart. */
object CardJson {
    fun encode(cards: List<Card>): String = JSONArray().apply { cards.forEach { put(encode(it)) } }.toString()

    fun decode(json: String): List<Card> = JSONArray(json).let { a -> (0 until a.length()).map { card(a.getJSONObject(it)) } }

    private fun encode(card: Card): JSONObject = when (card) {
        is Card.Added -> JSONObject().put("type", "added").put("id", card.id).put("note", card.noteId)
            .put("title", card.noteTitle).put("text", card.text).put("created", card.createdNote).put("undone", card.undone)
        is Card.Duplicate -> JSONObject().put("type", "duplicate").put("id", card.id).put("note", card.noteId)
            .put("title", card.noteTitle).put("text", card.text).put("status", card.status.name)
        is Card.Similar -> JSONObject().put("type", "similar").put("id", card.id).put("note", card.noteId).put("title", card.noteTitle)
            .put("line", card.old.number).put("old", card.old.text).put("newNote", card.newNoteId).put("new", card.new)
            .put("status", card.status.name)
        is Card.Recording -> JSONObject().put("type", "recording").put("id", card.id)
            .put("names", JSONArray(card.names)).put("status", card.status.name)
        is Card.Proposal -> encode(card.change).put("id", card.id).put("status", card.status.name)
    }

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
            is Change.DeleteNote -> json.put("type", "note").put("body", change.body)
        }
    }

    private fun card(o: JSONObject): Card {
        val id = o.getString("id")
        if (o.getString("type") == "recording") {
            val names = o.getJSONArray("names").let { a -> (0 until a.length()).map(a::getString) }
            return Card.Recording(id, names, ProposalStatus.valueOf(o.getString("status")))
        }
        val note = o.getLong("note")
        val title = o.getString("title")
        val change = when (val type = o.getString("type")) {
            "added" -> return Card.Added(id, note, title, o.getString("text"), o.getBoolean("created"), o.getBoolean("undone"))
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
            "note" -> Change.DeleteNote(note, title, o.getString("body"))
            else -> error("Unknown card type $type")
        }
        return Card.Proposal(id, change, ProposalStatus.valueOf(o.getString("status")))
    }
}
