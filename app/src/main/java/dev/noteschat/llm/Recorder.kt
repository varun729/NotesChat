package dev.noteschat.llm

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dev.noteschat.core.Speech

/** Records from the microphone into memory. Nothing is written to storage. */
class Recorder {
    @Volatile private var running = false

    fun prepare() {
        running = true
    }

    fun stop() {
        running = false
    }

    /** Records until [stop] or the [limit] in seconds, which may change meanwhile. The screen checks the permission first. */
    @SuppressLint("MissingPermission")
    fun record(limit: () -> Int, onSecond: (Int) -> Unit): ShortArray {
        val smallest = AudioRecord.getMinBufferSize(Speech.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, Speech.RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(smallest, Speech.RATE),
        )
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "The microphone is not available" }
            recorder.startRecording()
            var sound = ShortArray(30 * Speech.RATE)
            var size = 0
            while (running && size < limit() * Speech.RATE) {
                if (size == sound.size) sound = sound.copyOf(size * 2)
                val count = recorder.read(sound, size, minOf(Speech.RATE / 10, sound.size - size))
                check(count >= 0) { "The microphone stopped working" }
                if (size / Speech.RATE != (size + count) / Speech.RATE) onSecond((size + count) / Speech.RATE)
                size += count
            }
            return sound.copyOf(size)
        } finally {
            running = false
            recorder.release()
        }
    }
}
