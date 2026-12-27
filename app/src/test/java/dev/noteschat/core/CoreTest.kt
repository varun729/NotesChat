package dev.noteschat.core

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    private val notes = FakeNotes()
    private val cards = mutableListOf<Card>()
    private val applier = ChangeApplier(notes)
    private var ids = 0

    private fun call(name: String, vararg args: Pair<String, Any?>) =
        ModelReply("", listOf(ToolRequest(name, mapOf(*args))))

    private fun turn(message: String, vararg replies: ModelReply, pending: List<Change> = emptyList()) = runBlocking {
        val model = ScriptedModel(*replies)
        val answer = Agent(model, notes) { "several" }.run(message, LocalDateTime.of(2026, 12, 25, 13, 0), emptyList(), pending,
            { "c${ids++}" }, onCard = { cards += it }, onText = {})
        model to answer
    }

    private fun proposal() = cards.filterIsInstance<Card.Proposal>().last()
    private fun added() = cards.filterIsInstance<Card.Added>().last()

    @Test fun `new text is saved without asking`() {
        turn("buy milk", call("create_note", "title" to "Shopping", "text" to "milk"), ModelReply("Saved.", emptyList()))
        turn("and eggs", call("append_to_note", "note_id" to 1.0, "text" to "eggs"), ModelReply("Saved.", emptyList()))
        assertEquals("milk\neggs", notes.get(1)!!.body)
        assertEquals(2, cards.size)
        assertEquals(0, notes.destructiveWrites)
    }

    @Test fun `no tool call can alter existing text`() {
        notes.seed("Dentist", "Friday 4 pm\nBring reports")
        val before = notes.get(1)
        val destructive = listOf(
            call("replace_line", "note_id" to 1, "line" to 1, "new_text" to "Friday 5 pm"),
            call("delete_lines", "note_id" to 1, "lines" to listOf(1.0, 2.0)),
            call("rename_note", "note_id" to 1, "new_title" to "Doctor"),
            call("delete_note", "note_id" to 1),
        )
        destructive.forEach { turn("do it at 5", it, ModelReply("Waiting.", emptyList())) }
        assertEquals(before, notes.get(1))
        assertEquals(0, notes.destructiveWrites)
        assertEquals(4, cards.size)
        assertTrue(cards.all { it is Card.Proposal && it.status == ProposalStatus.PENDING })
    }

    @Test fun `confirmed changes are applied exactly`() {
        notes.seed("Dentist", "Friday 4 pm\nBring reports\nAsk about crown")
        turn("move it to 1 Jan at 5", call("replace_line", "note_id" to "1", "line" to "1", "new_text" to "1 Jan, 5 pm"), ModelReply("ok", emptyList()))
        assertTrue(applier.apply(proposal().change))
        assertEquals("1 Jan, 5 pm\nBring reports\nAsk about crown", notes.get(1)!!.body)
        turn("x", call("delete_lines", "note_id" to 1, "lines" to listOf(1, 3)), ModelReply("ok", emptyList()))
        assertTrue(applier.apply(proposal().change))
        assertEquals("Bring reports", notes.get(1)!!.body)
        turn("x", call("delete_note", "note_id" to 1), ModelReply("ok", emptyList()))
        assertTrue(applier.apply(proposal().change))
        assertNull(notes.get(1))
    }

    @Test fun `a confirmation follows a line that moved but never guesses`() {
        notes.seed("List", "a\nb\nc")
        val b = Change.DeleteLines(1, "List", listOf(LineRef(2, "b")))
        assertTrue(applier.apply(Change.DeleteLines(1, "List", listOf(LineRef(1, "a")))))
        assertTrue(applier.apply(b))
        assertEquals("c", notes.get(1)!!.body)
        assertFalse(applier.apply(b))

        notes.seed("Twice", "x\ny\nx")
        assertFalse(applier.apply(Change.ReplaceLine(2, "Twice", LineRef(2, "x"), "z")))
        assertFalse(applier.apply(Change.DeleteLines(2, "Twice", listOf(LineRef(1, "x"), LineRef(9, "y"), LineRef(2, "y")))))
        assertEquals("x\ny\nx", notes.get(2)!!.body)
    }

    @Test fun `deleting a note is refused if it gained text since the user saw it`() {
        notes.seed("Trip", "Flights")
        val change = Change.DeleteNote(1, "Trip", "Flights")
        notes.append(1, "Hotel booked")
        assertFalse(applier.apply(change))
        assertEquals("Flights\nHotel booked", notes.get(1)!!.body)
    }

    @Test fun `undo removes only the added text`() {
        notes.seed("Shopping", "milk")
        turn("eggs, bread", call("append_to_note", "note_id" to 1, "text" to "eggs\nbread"), ModelReply("", emptyList()))
        val card = added()
        notes.append(1, "jam")
        assertTrue(applier.undo(card))
        assertEquals("milk\njam", notes.get(1)!!.body)
        assertFalse(applier.undo(card))
        turn("idea", call("create_note", "title" to "Idea", "text" to "t"), ModelReply("", emptyList()))
        assertTrue(applier.undo(added()))
        assertNull(notes.get(2))
    }

    @Test fun `repeated and duplicate calls have one effect`() {
        turn("milk", call("create_note", "title" to "S", "text" to "milk"))
        assertEquals(1, notes.all().size)
        turn("x", call("delete_note", "note_id" to 1), ModelReply("ok", emptyList()))
        val first = proposal().change
        turn("x", call("delete_note", "note_id" to 1), ModelReply("ok", emptyList()), pending = listOf(first))
        assertEquals(1, cards.count { it is Card.Proposal })
    }

    @Test fun `bad arguments are reported back to the model`() {
        notes.seed("A", "one")
        val bad = listOf(
            call("append_to_note", "note_id" to 99, "text" to "x"),
            call("append_to_note", "note_id" to 1, "text" to "  "),
            call("replace_line", "note_id" to 1, "line" to 7, "new_text" to "x"),
            call("replace_line", "note_id" to 1, "line" to 1.5, "new_text" to "x"),
            call("replace_line", "note_id" to 1, "line" to 1, "new_text" to "one"),
            call("delete_lines", "note_id" to 1, "lines" to emptyList<Int>()),
            call("delete_lines", "note_id" to 1, "lines" to listOf("first")),
            call("format_disk"),
        )
        bad.forEach {
            val (model, _) = turn("x", it, ModelReply("hm", emptyList()))
            assertTrue(it.toString(), model.results.single().result.containsKey("error"))
        }
        assertTrue(cards.isEmpty())
        assertEquals("one", notes.get(1)!!.body)
    }

    @Test fun `long text is stored word for word`() {
        val long = (1..900).joinToString("\n") { "line $it of the pasted text" }
        val (model, _) = turn(long, call("create_note", "title" to "Paste", "text" to "\$MESSAGE"), ModelReply("Saved.", emptyList()))
        assertEquals(long, notes.get(1)!!.body)
        assertTrue(model.prompts.single().length < 6000)
    }

    @Test fun `prompt shows relevant notes with line numbers and stays bounded`() {
        repeat(300) { notes.seed("Topic $it", "body $it ".repeat(300)) }
        notes.seed("Dentist", "Appointment Friday\nDr Rao")
        val p = Prompt.user("when are my dentist appointments?", LocalDateTime.of(2026, 12, 25, 13, 0), listOf("e"), notes.all(), "")
        assertTrue(p.contains("[note 301] Dentist\n1| Appointment Friday\n2| Dr Rao"))
        assertTrue("${p.length}", p.length < 4000)
    }

    @Test fun `reading a long note can continue to its end`() {
        notes.seed("Long", (1..400).joinToString("\n") { "row $it" })
        val note = notes.get(1)!!
        var start = 1
        val seen = mutableListOf<String>()
        while (true) {
            val text = NoteFormat.note(note, 500, start)
            seen += Regex("\\d+\\| (.*)").findAll(text).map { it.groupValues[1] }
            start = Regex("start_line (\\d+)").find(text)?.groupValues?.get(1)?.toInt() ?: break
        }
        assertEquals(note.lines, seen)
        assertTrue(NoteFormat.note(Note(1, "T", "z".repeat(9000), 0), 500).length < 700)
    }

    @Test fun `search ranks titles and handles plurals and Hindi`() {
        notes.seed("Groceries", "milk")
        notes.seed("Meetings", "with Ravi about budget")
        notes.seed("दवाई", "रात को लेनी है")
        val all = notes.all()
        assertEquals("Meetings", NoteSearch.search(all, "What was the meeting about?", 3).first().title)
        assertEquals("दवाई", NoteSearch.search(all, "दवाई कब लेनी है", 3).first().title)
        notes.seed("Bijli", "electrician Suresh ka number 99000")
        assertEquals("Bijli", NoteSearch.search(notes.all(), "electrician ka number kya hai", 3).single().title)
        assertTrue(NoteSearch.search(all, "the and of", 3).isEmpty())
    }

    @Test fun `relative days are saved with a date`() {
        val today = LocalDate.of(2026, 12, 25)
        fun pin(text: String) = Dates.pin(text, today)
        assertEquals("Dentist tomorrow (Sat 26 Dec) at 4", pin("Dentist tomorrow at 4"))
        assertEquals("milk\nCall Ma day after tomorrow (Sun 27 Dec)", pin("milk\nCall Ma day after tomorrow"))
        assertEquals("Plumber Tuesday at 10 (noted Fri 25 Dec 2026)", pin("Plumber Tuesday at 10"))
        assertEquals("शनिवार को फोन (noted Fri 25 Dec 2026)", pin("शनिवार को फोन"))
        assertEquals("kal dentist hai (noted Fri 25 Dec 2026)", pin("kal dentist hai"))
        assertEquals("Shanivaar ko phone karna (noted Fri 25 Dec 2026)", pin("Shanivaar ko phone karna"))
        for (same in listOf("kalam aur kagaz", "Gym every Tuesday", "Tuesday 29 December at 10", "Dentist tomorrow (Sat 26 Dec) at 5", "milk")) {
            assertEquals(same, pin(same))
        }
    }

    @Test fun `a failed save is never reported as done`() {
        val (_, wrong) = turn("x", call("append_to_note", "note_id" to 9, "text" to "milk"), ModelReply("Saved.", emptyList()))
        assertTrue(wrong, wrong.endsWith(Agent.NOTHING_DONE) && !wrong.startsWith("Saved"))
        val (_, retried) = turn("x", call("append_to_note", "note_id" to 9, "text" to "milk"),
            call("create_note", "title" to "S", "text" to "milk"), ModelReply("Saved.", emptyList()))
        assertEquals("Saved.", retried)
    }

    @Test fun `answers name notes by title`() {
        notes.seed("Wifi", "mango")
        val (_, answer) = turn("x", ModelReply("It is mango, as per [note 1]. See Note 1, not note 7.", emptyList()))
        assertEquals("It is mango, as per \"Wifi\". See \"Wifi\", not note 7.", answer)
        val (_, twice) = turn("x", ModelReply("[note 1] Wifi\n1| mango\nSaved in [note 1] \"Wifi\" now.", emptyList()))
        assertEquals("\"Wifi\"\n1. mango\nSaved in \"Wifi\" now.", twice)
    }

    @Test fun `only a bare yes or no counts as an answer`() {
        assertEquals(Confirmation.Answer.YES, Confirmation.parse("Yes!"))
        assertEquals(Confirmation.Answer.YES, Confirmation.parse("ok."))
        assertEquals(Confirmation.Answer.YES_ALL, Confirmation.parse("yes to all"))
        assertEquals(Confirmation.Answer.NO, Confirmation.parse("Don’t"))
        assertNull(Confirmation.parse("yes but change it to 6 pm"))
        assertNull(Confirmation.parse("no meetings on Friday"))
    }
}
