package dev.noteschat

import android.content.Intent
import android.net.Uri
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
        if (savedInstanceState == null) takeShared(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
    }

    /** A photo that another app shares opens for cropping, like one from the gallery. */
    private fun takeShared(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val photo = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: return
        // Another app could name a file of this one, which must not get out of its folder that way.
        if (photo.scheme == "content" && photo.authority?.startsWith(packageName) != true) controller.openPhoto(photo)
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
