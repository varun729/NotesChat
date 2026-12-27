package dev.noteschat.musictest

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlin.concurrent.thread

/** Runs the read-only test and shows the times. The sign-in stays in memory and is gone when the test ends. */
class MainActivity : Activity() {
    private lateinit var output: TextView
    private lateinit var buttons: List<Button>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val gap = (16 * resources.displayMetrics.density).toInt()
        output = TextView(this).apply {
            textSize = 16f
            setTextIsSelectable(true)
            text = "This only reads. It adds, likes and deletes nothing.\n\n1. Test the search. It needs no sign-in.\n" +
                "2. Choose browser.json to list your playlists. The app does not store or show it.\n\n" +
                "ytmusicapi is unofficial. It can stop working, and using it may be against YouTube's terms."
        }
        val search = button("1. Test the search") { run(null) }
        val lists = button("2. Choose browser.json") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 1)
        }
        val copy = button("Copy the result") {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Music Test", output.text))
        }
        buttons = listOf(search, lists)
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(gap, gap, gap, gap)
                listOf<View>(search, lists, copy, output).forEach(::addView)
            })
        })
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }

    @Deprecated("Enough for a test")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data ?: return
        val text = read(uri)
        if (text == null) output.text = "The file could not be read, or it is too big for a browser.json." else run(text)
    }

    private fun read(uri: Uri): String? = try {
        contentResolver.openInputStream(uri)?.use { it.readNBytes(LIMIT + 1) }?.takeIf { it.size <= LIMIT }?.decodeToString()
    } catch (_: Exception) {
        null
    }

    private fun run(auth: String?) {
        buttons.forEach { it.isEnabled = false }
        output.text = "Working…"
        thread {
            val report = try {
                val start = SystemClock.elapsedRealtime()
                val first = !Python.isStarted()
                if (first) Python.start(AndroidPlatform(applicationContext))
                val started = SystemClock.elapsedRealtime() - start
                val (worked, text) = Python.getInstance().getModule("spike").callAttr("run", auth).asList().let { it[0].toBoolean() to it[1].toString() }
                "${if (worked) "IT WORKS" else "IT DID NOT WORK"}\n${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n" +
                    (if (first) "Start Python: %.2f s\n".format(started / 1000.0) else "") + text + if (auth != null && worked) "\n\nNow delete browser.json from the phone." else ""
            } catch (e: Throwable) {
                "IT DID NOT WORK\nPython itself failed: ${e.javaClass.simpleName}" // The message could hold parts of the file.
            }
            runOnUiThread {
                output.text = report
                buttons.forEach { it.isEnabled = true }
            }
        }
    }

    private companion object {
        const val LIMIT = 100_000
    }
}
