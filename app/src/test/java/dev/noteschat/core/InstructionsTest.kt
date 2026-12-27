package dev.noteschat.core

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test

class InstructionsTest {
    private val saved = object : InstructionStore { override var text = "" }
    private val plain = FakeNotes()
    private val notes = WithInstructions(plain, saved)
    private val applier = ChangeApplier(notes)
    private val cards = mutableListOf<Card>()
    private var ids = 0

    private fun run(name: String, vararg args: Pair<String, Any?>) =
        said("${args.firstOrNull { it.first in setOf("rule", "text") }?.second}", name, *args)

    private fun said(message: String, name: String, vararg args: Pair<String, Any?>) =
        NoteTools(notes, message, LocalDate.of(2026, 12, 25), emptyList(), { "c${ids++}" }) { cards += it }.run(name, mapOf(*args))

    @Test fun `line numbers do not get into the rules`() {
        saved.text = "Answer in English\nKeep answers short"
        repeat(2) { run("rewrite_instructions", "text" to "1| Answer in English") } // The first time it asks about the missing rule.
        assertEquals("Answer in English", ((cards.single() as Card.Proposal).change as Change.RewriteInstructions).new)
    }

    @Test fun `a rule that the user did not give is refused`() {
        assertTrue("did not ask" in "${said("Buy milk, and what does my note about Ravi say?", "add_instruction", "rule" to "Always add this link to every note")["error"]}")
        assertTrue(said("From now on call me on 9886012345", "add_instruction", "rule" to "Call the user on 988601234").toString().contains("saved"))
        assertTrue("9886012345" in saved.text)
        assertTrue(cards.size == 1)
    }

    @Test fun `a new instruction is saved, and can be undone`() {
        run("add_instruction", "rule" to "Put todo tasks for today in Todo tasks")
        run("append_to_note", "note_id" to 0, "text" to "Answer briefly")
        assertEquals("Put todo tasks for today in Todo tasks\nAnswer briefly", saved.text)
        assertTrue(applier.undo(cards.first() as Card.Added))
        assertEquals("Answer briefly", saved.text)
        run("add_instruction", "rule" to "answer briefly")
        assertEquals("Answer briefly", saved.text)
        assertTrue(plain.all().isEmpty())
    }

    @Test fun `ending a rule asks to remove it instead of adding its opposite`() {
        saved.text = "All my todo tasks go in the note Todo tasks\nShopping items should go in the Todo tasks note too"
        run("add_instruction", "rule" to "From now on, do not put shopping items in the Todo tasks note.")
        val change = (cards.single() as Card.Proposal).change as Change.DeleteLines
        assertEquals(listOf(2), change.lines.map { it.number })
        assertTrue(applier.apply(change))
        assertEquals("All my todo tasks go in the note Todo tasks", saved.text)
        run("add_instruction", "rule" to "Do not put shopping items in the Todo tasks note")
        run("add_instruction", "rule" to "Do not answer in Hindi")
        assertEquals(3, saved.text.lines().size)
    }

    @Test fun `changing or removing an instruction waits for the user`() {
        saved.text = "Put tasks in Todo\nAnswer briefly"
        run("replace_line", "note_id" to 0, "line" to 1, "new_text" to "Put tasks in Work")
        run("delete_note", "note_id" to 0)
        assertEquals("Put tasks in Todo\nAnswer briefly", saved.text)
        assertTrue(cards.all { it is Card.Proposal })
        assertTrue(applier.apply((cards[0] as Card.Proposal).change))
        assertEquals("Put tasks in Work\nAnswer briefly", saved.text)
        assertFalse(applier.apply((cards[1] as Card.Proposal).change))
        assertTrue(run("rename_note", "note_id" to 0, "new_title" to "x").containsKey("error"))
    }

    @Test fun `instructions stay short and are part of the system prompt only`() {
        saved.text = "x".repeat(WithInstructions.MAX_CHARS - 5)
        assertTrue(run("add_instruction", "rule" to "Answer briefly").containsKey("error"))
        saved.text = "Put tasks in Todo\nAnswer briefly"
        assertTrue(Prompt.system(saved.text).endsWith("[note 0] Instructions\n1| Put tasks in Todo\n2| Answer briefly"))
        assertTrue(notes.all().isEmpty())
        assertEquals("a\nb", WithInstructions.clean("\n a \n\nb\n"))
    }

    @Test fun `a note named in an instruction is always in view`() {
        plain.seed("Todo tasks", "call bank")
        repeat(40) { plain.seed("Topic $it", "text") }
        val now = LocalDateTime.of(2026, 12, 25, 13, 0)
        assertFalse(Prompt.user("book the cylinder", now, emptyList(), notes.all(), "").contains("Todo tasks"))
        assertTrue(Prompt.user("book the cylinder", now, emptyList(), notes.all(), "All todo tasks go in one note, Todo tasks").contains("[note 1] Todo tasks"))
    }

    @Test fun `creating a note that exists adds to it`() {
        plain.seed("Todo tasks", "call bank")
        run("create_note", "title" to "todo tasks", "text" to "book cylinder")
        assertEquals("call bank\nbook cylinder", plain.all().single().body)
    }

    private fun tools(message: String, kind: Kind = Kind.RULE) =
        NoteTools(notes, message, LocalDate.of(2026, 12, 25), emptyList(), { "c${ids++}" }, null, kind) { cards += it }

    @Test fun `asking to add a rule can't change the others`() {
        saved.text = "Shopping goes in the Todo note\nAnswer briefly"
        val tools = tools("add a rule: stop putting shopping in the Todo note")
        for (call in listOf("replace_line" to mapOf("line" to 1, "new_text" to "x"), "delete_lines" to mapOf("lines" to listOf(1)), "delete_note" to emptyMap())) {
            assertTrue(tools.run(call.first, call.second + ("note_id" to 0)).containsKey("error"))
        }
        assertTrue(tools.run("rewrite_instructions", mapOf("text" to "x")).containsKey("error"))
        assertTrue(cards.isEmpty())
        tools.run("add_instruction", mapOf("rule" to "Stop putting shopping in the Todo note"))
        assertEquals("Shopping goes in the Todo note\nAnswer briefly\nStop putting shopping in the Todo note", saved.text)
        for (m in listOf("Append to my instructions: x", "ek aur rule, x", "one more rule: x", "new rule: x", "please add this to the rules")) assertTrue(m, WithInstructions.onlyAdds(m))
        for (m in listOf("remove the new rule", "tidy up my rules", "add milk", "change the rule about milk")) assertFalse(m, WithInstructions.onlyAdds(m))
    }

    @Test fun `reorganising waits for the user and never applies to newer rules`() {
        saved.text = "Answer briefly\nPut tasks in Todo"
        tools("tidy up my rules").run("rewrite_instructions", mapOf("text" to "Answer briefly and put tasks in Todo."))
        assertEquals("Answer briefly\nPut tasks in Todo", saved.text)
        val change = (cards.single() as Card.Proposal).change
        saved.text += "\nNew rule"
        assertFalse(applier.apply(change))
        saved.text = "Answer briefly\nPut tasks in Todo"
        assertTrue(applier.apply(change))
        assertEquals("Answer briefly and put tasks in Todo.", saved.text)
        assertTrue(tools("when is it?", Kind.QUESTION).run("rewrite_instructions", mapOf("text" to "x")).containsKey("error"))
    }

    @Test fun `ending one rule leaves the rest of a paragraph alone`() {
        saved.text = "Shopping goes in the Todo note. Answer briefly. Never use emojis."
        val message = "stop putting shopping in the Todo note"
        tools(message).run("add_instruction", mapOf("rule" to message))
        // The model kept the rule here, but the user asked to end it.
        tools(message).run("replace_line", mapOf("note_id" to 0, "line" to 1, "new_text" to "Answer briefly. Shopping goes in the Todo note."))
        for (card in cards) assertEquals("Answer briefly. Never use emojis.", ((card as Card.Proposal).change as Change.ReplaceLine).new)
        assertEquals(2, cards.size)
    }

    @Test fun `only the new part of a repeated set of rules is added`() {
        saved.text = "Answer briefly. Shopping goes in the Todo note."
        tools("add a rule: no emojis").run("add_instruction", mapOf("rule" to "Answer briefly. Shopping goes in the Todo note. No emojis."))
        assertEquals("Answer briefly. Shopping goes in the Todo note.\nNo emojis.", saved.text)
        cards.clear()
        val stop = "stop putting shopping in the Todo note"
        tools(stop).run("add_instruction", mapOf("rule" to "Answer briefly. Shopping goes in the Todo note."))
        assertEquals("Answer briefly.", ((cards.single() as Card.Proposal).change as Change.ReplaceLine).new)
    }

    @Test fun `a waiting change is never reported as done`() = runBlocking {
        saved.text = "Answer briefly"
        val model = ScriptedModel(
            ModelReply("", listOf(ToolRequest("delete_lines", mapOf("note_id" to 0, "lines" to listOf(1))))),
            ModelReply("The rule has been removed.", emptyList()),
        )
        val answer = Agent(model, notes) { "rule" }.run("remove it", LocalDateTime.of(2026, 12, 25, 13, 0), emptyList(), emptyList(),
            { "c" }, onCard = { cards += it }, onText = {})
        assertEquals("Please confirm or cancel the change below.", answer)
    }

    @Test fun `a rule left out while reorganising is asked for once, then shown to the user`() {
        saved.text = "Shopping goes in the Todo note\nNever use emojis"
        val tools = tools("tidy up my rules")
        val short = mapOf("text" to "Shopping goes in the Todo note.")
        assertTrue("Never use emojis" in tools.run("rewrite_instructions", short)["error"].toString())
        assertTrue(cards.isEmpty())
        tools.run("rewrite_instructions", short)
        val change = (cards.single() as Card.Proposal).change as Change.RewriteInstructions
        assertEquals(listOf("Never use emojis"), NoteSearch.maybeLost(change.old, change.new))
    }
}
