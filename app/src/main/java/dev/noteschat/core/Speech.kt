package dev.noteschat.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Prepares recorded speech, 16 kHz mono, for the model. It hears at most 30 seconds at a time. */
object Speech {
    const val RATE = 16_000
    const val MAX_SECONDS = 180
    private const val LONGEST_PART = 28 * RATE
    private const val SHORTEST_PART = 18 * RATE
    private const val FRAME = RATE / 10
    private const val SILENCE = 120.0

    /** Longer speech is cut at the quietest moment available, to avoid cutting through a word. */
    fun parts(sound: ShortArray): List<IntRange> = buildList {
        var start = 0
        while (sound.size - start > LONGEST_PART) {
            val cut = (start + SHORTEST_PART..start + LONGEST_PART - FRAME step FRAME)
                .minBy { loudness(sound, it, it + FRAME) } + FRAME / 2
            add(start until cut)
            start = cut
        }
        if (start < sound.size) add(start until sound.size)
    }

    fun isSilent(sound: ShortArray): Boolean =
        (0..sound.size - FRAME step FRAME).none { loudness(sound, it, it + FRAME) > SILENCE }

    fun wav(sound: ShortArray, part: IntRange): ByteArray {
        val bytes = part.count() * 2
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(bytes)
            for (i in part) putShort(sound[i])
        }.array()
    }

    /** The words in the model's answer about one part, or nothing if it heard none. */
    fun words(answer: String): String =
        answer.replace(Regex("(?i)[\\[(]?no speech[])]?\\.?"), " ").replace(Regex("\\s+"), " ").trim()

    private fun loudness(sound: ShortArray, from: Int, to: Int): Double {
        var sum = 0.0
        for (i in from until to) sum += sound[i].toDouble() * sound[i]
        return sqrt(sum / (to - from))
    }
}
