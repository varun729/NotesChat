package dev.noteschat.llm

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import dev.noteschat.core.Speech

/** Records from the microphone into memory. Nothing is written to storage. */
class Recorder(context: Context) {
    private val focus = AudioFocus(context, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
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
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(smallest, 4 * 2 * Speech.RATE), // Four seconds, so that nothing is lost while the phone is busy loading the model.
        )
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "The microphone is not available" }
            focus.take()
            recorder.startRecording()
            var sound = ShortArray(30 * Speech.RATE)
            var size = 0
            while (running && size < limit() * Speech.RATE) {
                if (size == sound.size) sound = sound.copyOf(size * 2)
                val count = recorder.read(sound, size, minOf(Speech.RATE / 10, sound.size - size))
                // What was said until then is not thrown away.
                if (count < 0 && size > 0) break
                check(count >= 0) { "The microphone stopped working" }
                if (size / Speech.RATE != (size + count) / Speech.RATE) onSecond((size + count) / Speech.RATE)
                size += count
            }
            return sound.copyOf(size)
        } finally {
            running = false
            focus.give()
            recorder.release()
        }
    }
}
