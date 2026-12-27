package dev.noteschat.llm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/** Asks other apps to pause their music while this one records or plays. */
class AudioFocus(context: Context, gain: Int) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val request = AudioFocusRequest.Builder(gain)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()

    fun take() {
        manager.requestAudioFocus(request) // It goes on without it, too.
    }

    fun give() {
        manager.abandonAudioFocusRequest(request)
    }
}
