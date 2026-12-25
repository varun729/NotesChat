package dev.noteschat

import android.app.Application

class NotesChatApp : Application() {
    lateinit var controller: ChatController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = ChatController(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) controller.release()
    }
}
