package dev.noteschat

import android.app.Application
import dev.noteschat.core.Log

class NotesChatApp : Application() {
    lateinit var controller: ChatController
        private set

    override fun onCreate() {
        super.onCreate()
        val logs = AppLogs(this).also { it.start() }
        controller = ChatController(this, logs)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Android sends this whenever the app goes to the background, so it is no reason to give up the model.
        Log.i("App", "Android asks for memory, level $level")
    }
}
