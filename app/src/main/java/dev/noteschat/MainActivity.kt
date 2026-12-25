package dev.noteschat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.noteschat.ui.NotesChatUi

class MainActivity : ComponentActivity() {
    private val controller get() = (application as NotesChatApp).controller

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { NotesChatUi(controller) }
    }

    override fun onStart() {
        super.onStart()
        controller.onForeground()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) controller.onBackground()
    }
}
