package dev.noteschat.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TasksTest {
    private var saved = "" to 0L
    private val notes = FakeNotes()
    private var rules = ""
    private fun start(message: Long) = Tasks({ saved }, { stamp, from -> saved = stamp to from }).startOf(message, notes.all(), rules)

    @Test fun `a message is a new task once the notes have changed`() {
        notes.seed("Shopping", "milk")
        assertEquals(1L, start(1))
        assertEquals(1L, start(3)) // Only questions so far, so "and when is it?" still has its context.
        assertEquals(1L, start(5))
        notes.append(1, "eggs") // The chat saved something while it answered 5.
        assertEquals(7L, start(7))
        assertEquals(7L, start(9))
        notes.map[1] = notes.map[1]!!.copy(title = "Groceries") // Renamed in Obsidian.
        assertEquals(11L, start(11))
        rules = "Answer briefly"
        assertEquals(13L, start(13))
        notes.map.clear()
        assertEquals(15L, start(15))
        assertEquals(15L, start(17))
    }

    @Test fun `text that moves between notes is a change too`() {
        notes.seed("a", "bc")
        start(1)
        notes.map[1] = notes.map[1]!!.copy(title = "ab", body = "c")
        assertEquals(3L, start(3))
    }
}
