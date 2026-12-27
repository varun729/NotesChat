package dev.noteschat.core

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimilarTest {
    private val notes = FakeNotes()
    private val cards = mutableListOf<Card>()
    private val applier = ChangeApplier(notes)
    private val pairs = mutableMapOf<Pair<String, String>, Double>()
    private val meaning = object : Meaning {
        override fun scores(text: String, lines: List<String>) = DoubleArray(lines.size) { pairs[text to lines[it]] ?: 0.5 }
    }

    private fun add(note: Long?, text: String, meaning: Meaning? = null, recording: String? = null): Map<String, Any?> {
        val tools = NoteTools(notes, text, LocalDate.of(2026, 12, 26), emptyList(), { "c${cards.size}" }, recording, meaning = meaning) { cards += it }
        return if (note == null) tools.run("create_note", mapOf("title" to "New one", "text" to text))
        else tools.run("append_to_note", mapOf("note_id" to note, "text" to text))
    }

    @Test fun `an exact duplicate is not saved twice, and the rest of a list is`() {
        notes.seed("Shopping", "- Milk\neggs\n- [x] bread")
        add(1, "milk.\nbread\ncoffee")
        assertEquals("- Milk\neggs\n- [x] bread\nbread\ncoffee", notes.get(1)!!.body) // A finished item can come back.
        assertEquals("milk.", (cards[0] as Card.Duplicate).text)
        assertEquals("bread\ncoffee", (cards[1] as Card.Added).text)
        assertTrue("Nothing was added" in add(1, "Eggs")["status"].toString())
        assertEquals(1, notes.all().size)
    }

    @Test fun `a duplicate in another note counts only for a whole sentence`() {
        notes.seed("Home", "Society gate code is 4410")
        notes.seed("Shopping", "milk")
        add(null, "society gate code is 4410")
        assertEquals(2, notes.all().size)
        assertEquals("Home", (cards.single() as Card.Duplicate).noteTitle)
        add(null, "milk")
        assertEquals(3, notes.all().size)
        assertTrue(cards.none { it is Card.Similar })
    }

    @Test fun `running text is never cut because one line of it is known`() {
        notes.seed("Diary", "It rained")
        val text = "It rained\n" + "A long line of a story that must stay whole, with everything around it just as it was written. ".repeat(2)
        add(1, text)
        assertTrue(notes.get(1)!!.body.contains(text.trim()))
    }

    @Test fun `a similar line is saved, and the old one stays until the user replaces it`() {
        notes.seed("Dentist", "Friday 4 pm\nBring reports")
        pairs["Dentist is on Friday at 5" to "Friday 4 pm"] = 0.95
        pairs["Dentist is on Friday at 5" to "Bring reports"] = 0.9 // Near, but shares no words.
        add(null, "Dentist is on Friday at 5", meaning)
        assertEquals("Friday 4 pm\nBring reports", notes.get(1)!!.body)
        assertEquals(0, notes.destructiveWrites)
        val card = cards.filterIsInstance<Card.Similar>().single()
        assertEquals("Friday 4 pm", card.old.text)
        assertTrue(applier.replaceOld(card))
        assertEquals("Dentist is on Friday at 5 (noted Sat 26 Dec 2026)\nBring reports", notes.all().single().body)
        assertFalse(applier.replaceOld(card))
    }

    @Test fun `replacing within one note keeps the new line only, and a recording moves with its text`() {
        notes.seed("Codes", "gate 4410\nlocker 218")
        pairs["the gate code is 8821" to "gate 4410"] = 0.93
        add(1, "the gate code is 8821", meaning)
        assertTrue(applier.replaceOld(cards.filterIsInstance<Card.Similar>().single()))
        assertEquals("locker 218\nthe gate code is 8821", notes.get(1)!!.body)
        cards.clear()
        val link = "![[Voice 2026-12-26 101500.wav]]"
        pairs["locker is now 220" to "locker 218"] = 0.93
        add(null, "locker is now 220", meaning, link)
        assertTrue(applier.replaceOld(cards.filterIsInstance<Card.Similar>().single()))
        assertEquals("locker is now 220\n$link\nthe gate code is 8821", notes.all().single().body)
    }

    @Test fun `without the model, shared words are enough only when most agree`() {
        notes.seed("Bank", "call the bank about the home loan")
        notes.seed("School", "Kabir maths test on 5 January")
        val saved = Similar.lines(notes.all())
        assertEquals("Bank", Similar.find("bank ko home loan ke liye call karna hai", saved, null)!!.note.title)
        assertEquals(null, Similar.find("pay the home electricity bill", saved, null))
        assertEquals(null, Similar.find("bank", saved, null))
    }

    @Test fun `the model sees notes that are alike in meaning, and the answer tells the truth`() = runBlocking {
        notes.seed("Electrician contact", "Suresh 99000 11111")
        repeat(30) { notes.seed("Topic $it", "text") }
        pairs["bijli wale ko bulana hai" to "Suresh 99000 11111"] = 0.9
        val model = ScriptedModel(ModelReply("", listOf(ToolRequest("append_to_note", mapOf("note_id" to 1, "text" to "suresh 99000 11111")))), ModelReply("Saved!", emptyList()))
        var asked = ""
        val answer = Agent(model, notes, meaning) { asked = it; "save" }.run("bijli wale ko bulana hai", LocalDateTime.of(2026, 12, 26, 10, 0),
            emptyList(), emptyList(), { "c" }, onCard = { cards += it }, onText = {})
        assertTrue("1| Suresh 99000 11111" in asked)
        assertEquals("Already in \"Electrician contact\", so nothing was added.", answer)
    }
}
