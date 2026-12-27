package dev.noteschat.llm

import dev.noteschat.core.Log
import android.media.MediaPlayer
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Plays one recording at a time. */
class Player {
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
            next.start()
            player = next
            _playing.value = sound
        } catch (e: IOException) {
            Log.w("Player", "The recording could not be played", e)
            next.release()
        }
    }

    fun stop() {
        player?.release()
        player = null
        _playing.value = null
    }
}
