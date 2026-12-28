package dev.noteschat.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConsolidationTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var root: File
    private lateinit var notes: VaultNotes

    /** Everything is alike, so only the rules decide. */
    private val alike = object : Meaning {
        override fun scores(text: String, lines: List<String>) = DoubleArray(lines.size) { 0.9 }
    }

    @Before fun open() {
        root = folder.newFolder("vault")
        val paths = mutableListOf<String>()
        notes = VaultNotes(root, object : PathIds {
            override fun idOf(path: String): Long { if (path !in paths) paths += path; return paths.indexOf(path) + 1L }
            override fun pathOf(id: Long) = paths.getOrNull(id.toInt() - 1)
            override fun moved(from: String, to: String) { paths[paths.indexOf(from)] = to }
        })
    }

    private fun file(path: String, text: String) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun note(title: String) = notes.all().single { it.title == title }
    private fun files() = root.walkTopDown().filter { it.isFile && ".trash" !in it.path }.associate { it.relativeTo(root).path to it.readText() }
    private fun plan(keep: String, vararg merge: String) = Consolidation.planned(Consolidation.Group(note(keep), merge.map(::note)))

    @Test fun `joining keeps every word, and the old files go to the trash`() {
        file("Dentist.md", "Friday 4 pm\nBring reports\n")
        file("Tooth.md", "Ask about fees\nBring reports\n\n![[Voice 2026-12-26 101500.wav]]\n")
        assertNotNull(Consolidation.apply(plan("Dentist", "Tooth"), notes))
        assertEquals(mapOf("Dentist.md" to "Friday 4 pm\nBring reports\n\n## Tooth\n\nAsk about fees\nBring reports\n\n![[Voice 2026-12-26 101500.wav]]\n"), files())
        assertEquals("Ask about fees\nBring reports\n\n![[Voice 2026-12-26 101500.wav]]\n", File(root, ".trash/Tooth.md").readText())
    }

    @Test fun `undo puts all files back as they were`() {
        file("Dentist.md", "Friday 4 pm\n")
        file("Health/Tooth.md", "Ask about fees\n")
        file("Health/Gum.md", "Floss\n")
        val start = files()
        val before = Consolidation.apply(plan("Dentist", "Tooth", "Gum"), notes)!!
        assertEquals(1, files().size)
        assertTrue(Consolidation.undo(before, notes))
        assertEquals(start, files())
        assertFalse(Consolidation.undo(before, notes))
        assertEquals(start, files())
    }

    @Test fun `undo changes nothing once the trash was emptied`() {
        file("Dentist.md", "Friday 4 pm\n")
        file("Tooth.md", "Ask about fees\n")
        file("Gum.md", "Floss\n")
        val before = Consolidation.apply(plan("Dentist", "Tooth", "Gum"), notes)!!
        File(root, ".trash/Gum.md").delete()
        val joined = files()
        assertFalse(Consolidation.undo(before, notes))
        assertEquals(joined, files())
        assertTrue(File(root, ".trash/Tooth.md").isFile)
    }

    @Test fun `undo leaves a note alone that was edited since`() {
        file("Dentist.md", "Friday 4 pm\n")
        file("Tooth.md", "Ask about fees\n")
        val before = Consolidation.apply(plan("Dentist", "Tooth"), notes)!!
        File(root, "Dentist.md").appendText("New line\n")
        val edited = files()
        assertFalse(Consolidation.undo(before, notes))
        assertEquals(edited, files())
    }

    @Test fun `a plan does nothing if a note changed after it was made`() {
        file("Dentist.md", "Friday 4 pm\n")
        file("Tooth.md", "Ask about fees\n")
        val plan = plan("Dentist", "Tooth")
        File(root, "Tooth.md").appendText("More\n")
        val now = files()
        assertNull(Consolidation.apply(plan, notes))
        assertEquals(now, files())
    }

    @Test fun `notes that others depend on are never merged away`() {
        file("Linked.md", "a")
        file("Folder link.md", "b")
        file("Embedded.md", "c")
        file("On canvas.md", "d")
        file("Properties.md", "---\ntags: x\n---\ntext")
        file("Todo tasks.md", "e")
        file("Free.md", "[[Linked|see]] [x](Sub/Folder%20link.md) ![[Embedded#part]]")
        file("Board.canvas", """{"nodes":[{"type":"file","file":"On canvas.md"}]}""")
        val linked = notes.linked()
        val movable = notes.all().filter { !Consolidation.mustStay(it, linked, "Put tasks in Todo tasks") }.map { it.title }
        assertEquals(listOf("Free"), movable)
        val all = notes.all()
        val group = Consolidation.group(all) { it.title != "Free" }!!
        assertEquals(listOf("Free"), group.merge.map { it.title })
        assertNull(Consolidation.group(all) { true })
    }

    @Test fun `daily notes, templates and drawings are left out, and folders stay apart`() {
        for (name in listOf("2026-12-26", "Templates/Meeting", "Drawing.excalidraw", "Voice notes")) file("$name.md", "text")
        file("Empty.md", "\n")
        file("Work/Plan.md", "text")
        file("Home/Plan.md", "text")
        file("Home/Plans.md", "text")
        val sets = Consolidation.candidates(Consolidation.eligible(notes.all()), alike)
        assertEquals(listOf(setOf("Home")), sets.map { s -> s.notes.map { it.folder }.toSet() })
    }

    /** Closeness by the numbers in the titles: "A 10" and "B 12" are 0.98 alike. */
    private val byNumber = object : Meaning {
        private fun number(text: String) = text.substringAfter(' ').substringBefore(':').toDouble()
        override fun scores(text: String, lines: List<String>) = DoubleArray(lines.size) { 1 - Math.abs(number(text) - number(lines[it])) / 100 }
    }

    private fun sets(vararg titles: String) =
        Consolidation.candidates(titles.mapIndexed { i, t -> Note(i + 1L, t, "text", i.toLong()) }, byNumber)
            .map { c -> (if (c.sure) "" else "? ") + c.notes.joinToString("+") { it.title.substringBefore(' ') } }

    @Test fun `the closest pairs are checked even if none is close`() {
        assertEquals(listOf("A+B", "? B+C"), sets("A 0", "B 10", "C 40").take(2))
        assertEquals(listOf("? A+B", "? B+C", "? A+C"), sets("A 0", "B 30", "C 65"))
        assertEquals(emptyList<String>(), sets("A 0"))
    }

    @Test fun `few pairs are added, and no note is in all of them`() {
        val far = (0 until 40).map { "N$it ${it * 25}" }.toTypedArray()
        val some = sets(*far)
        assertEquals(Consolidation.MOST_MORE, some.size)
        assertTrue(some.all { it.startsWith("? ") })
        assertTrue(some.flatMap { it.drop(2).split("+") }.groupingBy { it }.eachCount().values.all { it <= 2 })
        assertEquals(Consolidation.MOST_SETS, sets(*(0 until 60).map { "N$it ${it / 2 * 50}" }.toTypedArray()).size)
    }

    @Test fun `each note ends up in one set only`() {
        val n = (0..9).map { Note(it.toLong(), "N$it", "text", 0) }
        fun ids(vararg found: List<Note>) = Consolidation.combine(found.toList()).map { s -> s.map { it.id.toInt() } }
        assertEquals(listOf(listOf(3, 4), listOf(0, 1, 2)), ids(listOf(n[0], n[1]), emptyList(), listOf(n[3], n[4]), listOf(n[1], n[2])))
        assertEquals(listOf(listOf(0, 1, 3, 4)), ids(listOf(n[0], n[1]), listOf(n[3], n[4]), listOf(n[1], n[3])))
        assertEquals(listOf(listOf(0, 1, 2, 3, 4, 5), listOf(6, 7)), ids(n.subList(0, 6), listOf(n[5], n[6], n[7])))
    }

    @Test fun `a stranger in a larger set is found by a second look`() = kotlinx.coroutines.runBlocking {
        val n = listOf("Car", "Service", "Trip", "Gym", "Yoga").mapIndexed { i, t -> Note(i.toLong(), t, "text", 0) }
        val asked = mutableListOf<String>()
        val found = Consolidation.find(listOf(n.take(3), n.drop(3)), { questions, onAnswer ->
            questions.forEachIndexed { i, q -> asked += q; onAnswer(i, if ("Trip" in q && "Service" !in q) "Together: none" else if ("Trip" in q) "Together: 1,2,3" else "Together: 1,2") }
        }) { _, _, _, _ -> }
        assertEquals(4, asked.size)
        assertEquals(setOf(listOf("Gym", "Yoga"), listOf("Car", "Service")), found.map { s -> s.map { it.title } }.toSet())
    }

    @Test fun `the reply says what was done`() {
        assertEquals("I compared 14 notes, and Gemma checked the 5 closest sets. None clearly belong together. Nothing was changed.", Consolidation.summary(14, 5, emptyList(), vault = true))
        assertEquals("I compared 1 note, but no two of them are in the same folder, so there was nothing to check. 2 others took no part, because they are daily notes, templates, drawings, empty or very long. Nothing was changed.",
            Consolidation.summary(1, 0, emptyList(), vault = true, leftOut = 2))
    }

    @Test fun `only the last line of the model's answer counts`() {
        val set = listOf("A", "B", "C").mapIndexed { i, t -> Note(i + 1L, t, "x", 0) }
        assertEquals(listOf("A", "C"), Consolidation.parse("1. trip 2\n2. car\n3. trip\nTogether: 1, 3", set).map { it.title })
        assertTrue(Consolidation.parse("1. a\nTogether: none", set).isEmpty())
        assertTrue(Consolidation.parse("1. a 2. b", set).isEmpty())
        assertTrue(Consolidation.parse("Together: 2", set).isEmpty())
        assertTrue(Consolidation.parse("Together: 2, 9", set).isEmpty())
    }

    @Test fun `asking for it is told apart from other messages`() {
        for (m in listOf("Consolidate all my notes", "please tidy up my obsidian vault", "consolidate all notes in obsidian vault",
            "merge all the notes", "organise my notes", "consolidate the vault")) assertTrue(m, Consolidation.isAskedFor(m))
        for (m in listOf("add: organise my notes", "tidy up my rules", "merge the gym note and the yoga note", "remind me to clean up my notes",
            "from now on combine all my notes in one place", "clean the kitchen", "what is in my notes?")) assertFalse(m, Consolidation.isAskedFor(m))
    }

    @Test fun `code and tables keep repeated lines`() {
        val keep = Note(1, "A", "x = 1\n| a | b |", 0)
        val code = Note(2, "B", "```\nx = 1\n```", 0)
        assertEquals("x = 1\n| a | b |\n\n## B\n\n```\nx = 1\n```", Consolidation.join(Consolidation.Group(keep, listOf(code))).body)
        assertEquals(0, Consolidation.join(Consolidation.Group(keep, listOf(code))).repeats)
    }
}
