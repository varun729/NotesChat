package dev.noteschat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    private val names = listOf("Ayush", "Ishaan", "Sooraj", "Kavya")

    @Test fun `words that sound like a name get its spelling`() {
        assertEquals("Ayush aur Ishaan ko Sooraj ke ghar jaana hai", Names.fix("Aayush aur Ishan ko Suraj ke ghar jaana hai", names))
        assertEquals("Kavya's class", Names.fix("Kaviya's class", names))
        assertEquals("kal Kavya aayegi", Names.fix("kal kavya aayegi", names))
    }

    @Test fun `ordinary words and other names stay`() {
        val text = "suraj nikla, Aarush ka test 5 January ko hai"
        assertEquals(text, Names.fix(text, names))
        assertEquals("Ayusha", Names.fix("Ayusha", names))
        assertEquals("Ishan", Names.fix("Ishan", emptyList()))
    }

    @Test fun `names come from the user first, then instructions and notes about people`() {
        val notes = FakeNotes()
        notes.seed("Family", "Kavya - daughter, class 5\nMy son is Ayush")
        notes.seed("Shopping", "Milk\nBread")
        val rules = "Put tasks in one note. Homework of Ishaan goes in the note School\nAnswer briefly"
        assertEquals(listOf("Sooraj", "Ishaan", "School", "Kavya", "Ayush"), Names.known(listOf("Sooraj"), rules, notes.all()))
        assertEquals(listOf("Kavya", "Ayush", "Mira Rao"), Names.parse(" Kavya, Ayush\n\nMira Rao\nKavya"))
    }

    @Test fun `the request names them only if there are any`() {
        assertEquals("", Names.hint(emptyList()))
        assertTrue(Names.hint(names).endsWith("Ayush, Ishaan, Sooraj, Kavya."))
        assertFalse(Names.sound("Tarun") == Names.sound("Varun"))
        assertEquals(Names.sound("Sophie"), Names.sound("Sofee"))
    }
}
