package dev.noteschat.core

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingsTest {
    @get:Rule val temp = TemporaryFolder()
    private val name = Recordings.fileName(LocalDateTime.of(2026, 12, 25, 20, 6, 12))
    private fun sound(text: String = "sound") = File(temp.newFolder(), name).apply { writeText(text) }

    @Test fun `a recording is saved under its own name and never replaces another`() {
        val recordings = Recordings(File(temp.root, "r"))
        assertEquals("![[Voice 2026-12-25 200612.wav]]", recordings.save(sound("one")))
        val second = recordings.save(sound("two"))
        assertEquals(listOf("Voice 2026-12-25 200612 2.wav"), Recordings.names(second))
        assertEquals("one", recordings.find(name)!!.readText())
        assertEquals("two", recordings.find(Recordings.names(second).single())!!.readText())
        recordings.remove(name)
        assertNull(recordings.find(name))
    }

    @Test fun `in a vault a moved recording is found, and removing it uses the trash`() {
        val vault = temp.newFolder("vault")
        val recordings = Recordings(File(vault, "Recordings"), vault, File(vault, ".trash"))
        recordings.save(sound())
        val moved = File(vault, "Other/$name").apply { parentFile!!.mkdirs() }
        File(vault, "Recordings/$name").renameTo(moved)
        assertEquals(moved, recordings.find(name))
        recordings.remove(name)
        assertNull(recordings.find(name))
        assertTrue(File(vault, ".trash/$name").isFile)
    }

    @Test fun `the first text of a message gets the recording, and undo takes both back`() {
        val notes = FakeNotes()
        notes.seed("Home", "old")
        val cards = mutableListOf<Card>()
        val link = "![[$name]]"
        val tools = NoteTools(notes, "m", LocalDate.of(2026, 12, 25), emptyList(), { "c" }, link) { cards += it }
        tools.run("append_to_note", mapOf("note_id" to 9, "text" to "x"))
        tools.run("append_to_note", mapOf("note_id" to 1, "text" to "call plumber"))
        tools.run("create_note", mapOf("title" to "New", "text" to "more"))
        assertEquals("old\ncall plumber\n$link", notes.get(1)!!.body)
        assertEquals("more", notes.get(2)!!.body)
        assertTrue(ChangeApplier(notes).undo(cards.first() as Card.Added))
        assertEquals("old", notes.get(1)!!.body)
    }

    @Test fun `the model sees that there is a recording but not its file`() {
        val note = Note(1, "Home", "call plumber\n![[$name]]", 0)
        assertEquals("[note 1] Home\n1| call plumber\n2| (voice recording)", NoteFormat.note(note, 500))
        assertFalse("wav" in note.bodyWords || "2026" in note.bodyWords)
    }
}
