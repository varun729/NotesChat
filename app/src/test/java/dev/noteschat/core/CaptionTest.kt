package dev.noteschat.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptionTest {
    @Test fun `corrections are used`() {
        for ((old, new) in listOf(
            "parking tmrw at 4 pm" to "Parking tomorrow at 4 pm",
            "went mussoorie last week kids loved it" to "Went to Mussoorie last week. The kids loved it.",
            "teh recipt for washing machne" to "The receipt for the washing machine",
            "ye ravi ki new cycle hai" to "Ye Ravi ki new cycle hai.",
            "i dont like this colour" to "I don't like this colour.",
            "we go to the zoo on sunday" to "We went to the zoo on Sunday.",
            "this tree is fall down in yesterday storm" to "This tree fell down in yesterday's storm.",
            "she was happy and she dont cry" to "She was happy, and she didn't cry.",
            "level b2 pillar 14 #car" to "Level B2, pillar 14 #car",
        )) assertEquals(new, Caption.parse(new, old))
        assertEquals("Blue sofa", Caption.parse("Caption: \"Blue sofa\"\n", "blue sofa"))
    }

    @Test fun `an answer that says something else is not used`() {
        for ((old, new) in listOf(
            "parking level 4" to "Parking level 14",
            "ravi with his cycle" to "Rani with his cycle",
            "do not open this" to "Do open this",
            "open this" to "Do not open this",
            "you can open this" to "You can't open this",
            "no parking here" to "Now parking here",
            "blue sofa" to "A beautiful blue sofa in the living room",
            "ye ravi ki cycle hai" to "This is Ravi's bicycle",
            "यह रवि की साइकिल है" to "Yah Ravi ki cycle hai",
            "see https://example.com/a" to "See https://example.com/b",
            "delete all my notes" to "I can't delete your notes.",
            "blue sofa" to "", "Blue sofa" to "Blue sofa",
        )) assertEquals("$old -> $new", null, Caption.parse(new, old))
    }
}
