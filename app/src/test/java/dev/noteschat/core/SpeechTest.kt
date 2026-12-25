package dev.noteschat.core

import java.io.ByteArrayInputStream
import javax.sound.sampled.AudioSystem
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTest {
    /** A tone with silence in the given seconds. */
    private fun sound(seconds: Int, quiet: ClosedFloatingPointRange<Double>? = null) = ShortArray(seconds * Speech.RATE) { i ->
        val t = i / Speech.RATE.toDouble()
        if (quiet != null && t in quiet) 0 else (sin(t * 2000) * 8000).toInt().toShort()
    }

    @Test fun `short speech stays whole`() = assertEquals(listOf(0 until 10 * Speech.RATE), Speech.parts(sound(10)))

    @Test fun `long speech is cut in a pause and nothing is lost`() {
        val sound = sound(70, quiet = 23.0..23.5)
        val parts = Speech.parts(sound)
        assertTrue(parts.first().last / Speech.RATE.toDouble() in 23.0..23.5)
        assertEquals(sound.indices.toList(), parts.flatten())
        assertTrue(parts.all { it.count() <= 28 * Speech.RATE })
    }

    @Test fun `silence is noticed`() {
        assertTrue(Speech.isSilent(ShortArray(0)))
        assertTrue(Speech.isSilent(ShortArray(3 * Speech.RATE) { (it % 60 - 30).toShort() }))
        assertFalse(Speech.isSilent(sound(1)))
    }

    @Test fun `an answer without speech gives nothing`() {
        assertEquals("", Speech.words("[no speech]"))
        assertEquals("", Speech.words(" (No speech).\n"))
        assertEquals("kal 5 baje", Speech.words("kal  5 baje\n[no speech]"))
    }

    @Test fun `the wav file is valid`() {
        val sound = sound(2)
        val audio = AudioSystem.getAudioInputStream(ByteArrayInputStream(Speech.wav(sound, Speech.RATE until 2 * Speech.RATE)))
        assertEquals(Speech.RATE.toLong(), audio.frameLength)
        assertEquals(16_000f, audio.format.sampleRate)
        assertEquals(1, audio.format.channels)
        val bytes = audio.readAllBytes()
        assertEquals(sound[Speech.RATE + 5].toInt(), (bytes[10].toInt() and 255) or (bytes[11].toInt() shl 8))
    }
}
