package dev.noteschat.core

import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionTest {
    private val saved = object : InstructionStore { override var text = "" }
    private val plain = FakeNotes()
    private val notes = WithInstructions(plain, saved)
    private val cards = mutableListOf<Card>()
    private val requests = mutableListOf<String>()
    private val create = call("create_note", "title" to "Dentist", "text" to "Friday at five")

    private fun call(name: String, vararg args: Pair<String, Any?>) = ModelReply("", listOf(ToolRequest(name, mapOf(*args))))

    private fun turn(decision: String, vararg calls: ModelReply, seen: MutableList<Kind> = mutableListOf()) = runBlocking {
        val model = ScriptedModel(*calls, ModelReply("Okay.", emptyList()))
        val answer = Agent(model, notes) { requests += it; decision }.run(
            "the message", LocalDateTime.of(2026, 12, 25, 13, 0), emptyList(), emptyList(), { "c" },
            onKind = { seen += it; assertTrue(model.prompts.isEmpty()) }, onCard = { cards += it }, onText = {},
        )
        model to answer
    }

    @Test fun `the kind is decided before the message is answered`() {
        val seen = mutableListOf<Kind>()
        val (model, _) = turn("question", seen = seen)
        assertEquals(listOf(Kind.QUESTION), seen)
        assertTrue(requests.single().endsWith("the message"))
        assertTrue(Kind.QUESTION.guidance in model.prompts.single())
    }

    @Test fun `a model that says saved without saving is asked once more`() {
        val (model, answer) = turn("save", ModelReply("I have saved it.", emptyList()), create, ModelReply("Saved in Dentist.", emptyList()))
        assertEquals(2, model.prompts.size)
        assertTrue(plain.all().single().body.startsWith("Friday at five"))
        assertEquals("Saved in Dentist.", answer)
    }

    @Test fun `an answer never claims something was saved when it was not`() {
        for (reply in listOf("I have saved it.", "save", "Maine ise add kar diya hai.", "delete_lines{lines:[3],note_id:1}")) {
            val (model, answer) = turn("save", ModelReply(reply, emptyList()), ModelReply(reply, emptyList()))
            assertEquals(2, model.prompts.size)
            assertEquals("Saved.", answer) // The app has saved it by itself.
            assertEquals(1, plain.all().size)
            plain.map.clear()
            val (_, question) = turn("question", ModelReply(reply, emptyList()), ModelReply(reply, emptyList()))
            assertFalse(question, question.startsWith("I have saved"))
        }
    }

    private class Failing(private val afterTool: Boolean) : ChatModel {
        override suspend fun sendUser(text: String, onText: (String) -> Unit): ModelReply {
            if (!afterTool) error("full")
            return ModelReply("", listOf(ToolRequest("create_note", mapOf("title" to "Dentist", "text" to "Monday afternoon"))))
        }
        override suspend fun sendToolResults(results: List<ToolResult>, onText: (String) -> Unit): ModelReply = error("full")
    }

    @Test fun `new text is kept when the model fails`() {
        for (afterTool in listOf(true, false)) {
            val answer = runBlocking {
                Agent(Failing(afterTool), notes) { "save" }.run("the whole long message to keep", LocalDateTime.of(2026, 12, 25, 13, 0),
                    emptyList(), emptyList(), { "c" }, onCard = { cards += it }, onText = {})
            }
            assertEquals("Saved.\n\n${Agent.STOPPED} Reason: full", answer)
        }
        assertEquals(setOf("Dentist", "the whole long message to"), plain.all().map { it.title }.toSet())
        assertTrue(plain.all().any { it.body == "the whole long message to keep" })
    }

    @Test fun `a repeated save adds nothing and says nothing about duplicates`() {
        turn("save", create, call("append_to_note", "note_id" to 1, "text" to "Friday at five"))
        assertEquals(1, plain.all().single().lines.size)
        assertTrue(cards.single() is Card.Added)
    }

    @Test fun `a model that falls silent after reading is asked to go on`() {
        plain.seed("Gym", "Monday")
        val (model, answer) = turn("question", call("read_note", "note_id" to 1), ModelReply("", emptyList()), ModelReply("On Monday.", emptyList()))
        assertEquals(2, model.prompts.size)
        assertEquals("On Monday.", answer)
    }

    @Test fun `a question back to the user is not disturbed`() {
        val (model, answer) = turn("delete", ModelReply("Which one do you mean?", emptyList()))
        assertEquals(1, model.prompts.size)
        assertEquals("Which one do you mean?", answer)
    }

    @Test fun `a question saves nothing`() {
        val (_, answer) = turn("question", create, call("add_instruction", "rule" to "x"))
        assertTrue(plain.all().isEmpty() && cards.isEmpty() && saved.text.isEmpty())
        assertTrue(Agent.NOTHING_DONE in answer)
    }

    @Test fun `a request to delete waits for the user, and anything new in the message is still saved`() {
        plain.seed("Gym", "Monday")
        turn("delete", create, call("delete_note", "note_id" to 1))
        assertEquals("Monday", plain.get(1)!!.body)
        assertEquals("Dentist", plain.get(2)!!.title)
        assertEquals(ProposalStatus.PENDING, cards.filterIsInstance<Card.Proposal>().single().status)
    }

    @Test fun `new information saves at once but can't suggest a deletion`() {
        plain.seed("Gym", "Monday")
        turn("save", create, call("delete_note", "note_id" to 1))
        assertTrue(cards.single() is Card.Added)
        assertEquals(2, plain.all().size)
    }

    @Test fun `a rule goes to the instructions only`() {
        plain.seed("Gym", "Monday")
        turn("rule", create, call("append_to_note", "note_id" to 1, "text" to "x"), call("append_to_note", "note_id" to 0, "text" to "Answer briefly"))
        assertEquals("Answer briefly", saved.text)
        assertEquals("Monday", plain.all().single().body)
    }

    @Test fun `a question with something to save is not blocked`() {
        assertEquals(Kind.SEVERAL, Decision.kind("question", "when is the plumber coming? aur tamatar likh do"))
        assertEquals(Kind.QUESTION, Decision.kind("question", "when is the plumber coming?"))
        assertEquals(Kind.SAVE, Decision.kind("save", "milk and eggs"))
    }

    @Test fun `an unclear decision blocks nothing`() {
        assertEquals(Kind.DELETE, Kind.parse(" **Delete**.\n"))
        assertEquals(Kind.SEVERAL, Kind.parse(""))
        assertEquals(Kind.SEVERAL, Kind.parse("no idea"))
        assertTrue(Kind.SEVERAL.blocked.isEmpty())
        turn("???", create)
        assertFalse(plain.all().isEmpty())
    }

    /** A context of 2048 tokens must hold the prompt, the tools, a turn and its answer. */
    @Test fun `the short prompt names every kind and tool, and is much shorter`() {
        val short = Prompt.system("", Room.SMALL)
        for (kind in Kind.entries) assertTrue(kind.word, "- ${kind.word}:" in short)
        fun names(specs: List<String>) = specs.map { it.substringAfter("\"name\":\"").substringBefore('"') }
        assertEquals(names(ToolSpecs.all), names(ToolSpecs.short))
        val used = short.length + ToolSpecs.short.sumOf { it.length }
        assertTrue("$used", used < 0.65 * (Prompt.system("").length + ToolSpecs.all.sumOf { it.length }))
        val notes = List(30) { Note(it + 1L, "Trip $it", "hotel ".repeat(400), 0) }
        val turn = Prompt.user("hotel " + "x".repeat(3000), java.time.LocalDateTime.of(2026, 12, 25, 13, 0), emptyList(), notes, "", room = Room.SMALL)
        assertTrue("${turn.length}", turn.length < 2300)
        assertTrue(NoteTools.MESSAGE_TOKEN in turn)
    }
}
