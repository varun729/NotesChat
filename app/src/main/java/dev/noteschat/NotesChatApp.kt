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
        Log.i("App", "Android asks for memory, level $level")
        if (level >= TRIM_MEMORY_BACKGROUND) controller.release()
    }
}
