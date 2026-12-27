package dev.noteschat.llm

import dev.noteschat.core.Log
import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Plays one recording at a time. */
class Player(context: Context) {
    private val focus = AudioFocus(context, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
    private var player: MediaPlayer? = null
    private val _playing = MutableStateFlow<File?>(null)
    val playing: StateFlow<File?> = _playing.asStateFlow()

    fun toggle(sound: File) {
        val same = _playing.value == sound
        stop()
        if (same) return
        val next = MediaPlayer()
        try {
            next.setDataSource(sound.path)
            next.setOnCompletionListener { stop() }
            next.prepare()
            focus.take()
            next.start()
            player = next
            _playing.value = sound
        } catch (e: IOException) {
            Log.w("Player", "The recording could not be played", e)
            next.release()
        }
    }

    fun stop() {
        if (player != null) focus.give()
        player?.release()
        player = null
        _playing.value = null
    }
}
