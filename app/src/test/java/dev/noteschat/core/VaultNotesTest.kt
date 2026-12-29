package dev.noteschat.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultNotesTest {
    @get:Rule val folder = TemporaryFolder()
    private val ids = object : PathIds {
        val paths = mutableListOf<String?>()
        override fun idOf(path: String): Long {
            if (path !in paths) paths += path
            return paths.indexOf(path) + 1L
        }
        override fun pathOf(id: Long) = paths.getOrNull(id.toInt() - 1)
        override fun moved(from: String, to: String) { paths[paths.indexOf(from)] = to }
    }
    private val root get() = folder.root
    private val vault by lazy { VaultNotes(root, ids) }
    private val applier by lazy { ChangeApplier(vault) }

    private fun file(path: String, text: String) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun note(title: String) = vault.all().single { it.title == title }

    @Test fun `reads markdown files and skips Obsidian's own folders`() {
        file("Home.md", "a"); file("Work/Plan.md", "b"); file("image.png", "x")
        file(".obsidian/x.md", "no"); file(".trash/Old.md", "no")
        assertEquals(setOf("Home", "Plan"), vault.all().map { it.title }.toSet())
    }

    @Test fun `appending keeps front matter, line endings and the last newline`() {
        val unix = file("Unix.md", "---\ntags: [a]\n---\n# T\nold\n")
        val dos = file("Dos.md", "old\r\nlines\r\n")
        val bare = file("Bare.md", "old")
        listOf("Unix", "Dos", "Bare").forEach { vault.append(note(it).id, "new\nmore") }
        assertEquals("---\ntags: [a]\n---\n# T\nold\nnew\nmore\n", unix.readText())
        assertEquals("old\r\nlines\r\nnew\r\nmore\r\n", dos.readText())
        assertEquals("old\nnew\nmore", bare.readText())
        assertTrue(root.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test fun `confirmed edits change only the line`() {
        val f = file("List.md", "a\r\nb\r\nc\r\n")
        assertTrue(applier.apply(Change.ReplaceLine(note("List").id, "List", LineRef(2, "b"), "B")))
        assertEquals("a\r\nB\r\nc\r\n", f.readText())
    }

    @Test fun `an edit made in Obsidian meanwhile is never overwritten`() {
        val f = file("Trip.md", "Flights")
        val seen = note("Trip")
        f.writeText("Flights booked!")
        assertFalse(vault.replaceIfUnchanged(seen, "Trip", "x"))
        assertFalse(applier.apply(Change.DeleteNote(seen.id, "Trip", "Flights")))
        assertEquals("Flights booked!", f.readText())
        assertEquals("Flights booked!", note("Trip").body)
    }

    @Test fun `deleted notes go to the vault trash`() {
        file(".trash/A.md", "earlier"); file("Sub/A.md", "text")
        val a = note("A")
        assertTrue(applier.apply(Change.DeleteNote(a.id, "A", "text")))
        assertNull(vault.get(a.id))
        assertEquals("earlier", File(root, ".trash/A.md").readText())
        assertEquals("text", File(root, ".trash/A 2.md").readText())
    }

    @Test fun `new notes get safe names and never replace a file`() {
        file("Plan.md", "mine")
        assertEquals("Plan 2", vault.create("Plan", "x").title)
        assertEquals("mine", File(root, "Plan.md").readText())
        assertEquals("etc passwd", vault.create("../etc/passwd", "x").title)
        assertEquals("Note", vault.create("...", "x").title)
        assertEquals("शनिवार के काम", vault.create("शनिवार के काम", "x").title)
    }

    @Test fun `renaming keeps the number and the folder`() {
        file("Work/Old.md", "t")
        val id = note("Old").id
        assertTrue(applier.apply(Change.RenameNote(id, "Old", "New: name")))
        assertEquals("New name", vault.get(id)!!.title)
        assertTrue(File(root, "Work/New name.md").isFile)
    }

    @Test fun `finds vaults`() {
        file("Documents/Mine/.obsidian/app.json", "{}"); file("Android/data/x/.obsidian/app.json", "{}")
        assertEquals(listOf("Mine"), VaultNotes.find(root).map { it.name })
    }

    @Test fun `a file in another encoding is not spoilt, and the case of a title can be changed`() {
        val file = File(root, "Cafe.md").apply { writeBytes(byteArrayOf(0x43, 0x61, 0x66, 0xE9.toByte(), 0x0A)) }
        val bytes = file.readBytes().toList()
        assertTrue(runCatching { vault.append(vault.all().first { it.title == "Cafe" }.id, "new") }.isFailure)
        assertEquals(bytes, file.readBytes().toList())
        File(root, "shopping.md").writeText("a\r\nb\n")
        val list = vault.all().first { it.title == "shopping" }
        assertTrue(vault.replaceIfUnchanged(list, "Shopping", list.body))
        assertTrue(File(root, "Shopping.md").isFile)
        vault.append(list.id, "c")
        assertEquals("a\r\nb\nc\n", File(root, "Shopping.md").readText())
    }

    @Test fun `a new note says when it was created, and every change keeps that`() {
        val at = java.time.LocalDateTime.of(2026, 12, 29, 15, 25)
        val head = "---\ncreated: 2026-12-29T15:25:00\n---\n"
        val vault = VaultNotes(root, ids) { at }
        val note = vault.create("Dentist", "Friday")
        val file = File(root, "Dentist.md")
        assertEquals(head + "Friday", file.readText())
        assertEquals("Friday" to at, note.body to note.created)
        val more = vault.append(note.id, "4 pm")!!
        assertEquals(listOf("Friday", "4 pm"), more.lines)
        assertTrue(ChangeApplier(vault).apply(Change.ReplaceLine(note.id, "Dentist", LineRef(2, "4 pm"), "5 pm")))
        assertEquals(head + "Friday\n5 pm", file.readText())
        // Undoing a new note still removes it.
        val other = vault.create("Tooth", "Fees")
        val name = vault.toTrash(other)!!
        assertEquals(head + "Fees", File(root, ".trash/$name").readText())
        assertTrue(vault.takeBack(other.id, name, replace = false))
        assertTrue(ChangeApplier(vault).undo(Card.Added("c", other.id, "Tooth", "Fees", createdNote = true)))
        assertTrue(!File(root, "Tooth.md").exists())
        // Other properties, added in Obsidian, stay in the text as before.
        file.writeText("---\ntags: [a]\ncreated: 2026-12-29T15:25\n---\nFriday\n")
        file.setLastModified(1_000_000)
        val both = vault.get(note.id)!!
        assertTrue(both.body.startsWith("---\ntags"))
        assertEquals(at, both.created)
        vault.append(note.id, "x")
        assertEquals("---\ntags: [a]\ncreated: 2026-12-29T15:25\n---\nFriday\nx\n", file.readText())
        // One that comes from the app keeps its own time, or has none.
        assertEquals("a", vault.create("Old", "a", null).let { File(root, "Old.md").readText() })
        // An emptied note keeps it too, and so does one with Windows line ends.
        File(root, "Dos.md").writeText("---\r\ncreated: 2026-12-29T15:25:00\r\n---\r\na\r\n")
        val dos = vault.all().single { it.title == "Dos" }
        assertEquals("a", dos.body)
        assertTrue(vault.replaceIfUnchanged(dos, "Dos", ""))
        assertEquals("", vault.get(dos.id)!!.body)
        vault.append(dos.id, "b")
        assertTrue(File(root, "Dos.md").readText().startsWith("---\r\ncreated: 2026-12-29T15:25:00\r\n---\r\n"))
        assertEquals("b", vault.get(dos.id)!!.body.trim())
    }

    @Test fun `joined notes keep the time of each`() {
        val at = java.time.LocalDateTime.of(2026, 12, 29, 9, 5)
        val a = Note(1, "Dentist", "Friday", 0, created = at)
        val b = Note(2, "Tooth", "Fees", 0, created = at.plusHours(8))
        assertEquals("Friday\n\n## Tooth\n\nCreated 29 Dec 2026, 5:05 pm\n\nFees", Consolidation.join(Consolidation.Group(a, listOf(b))).body)
        assertEquals("29 Dec 2026, 9:05 am", Created.describe(at))
    }
}
