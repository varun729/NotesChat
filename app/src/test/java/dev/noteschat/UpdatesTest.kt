package dev.noteschat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.noteschat.data.Release
import dev.noteschat.data.UpdateState
import dev.noteschat.data.Updates
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdatesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val apk = ByteArray(200_000) { (it % 251).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private val asked = mutableListOf<String>()

    private fun json(version: String, sha: String = this.sha, url: String = "https://github.com/varun729/NotesChat/releases/download/v$version/NotesChat-$version.apk") =
        """{"tag_name":"v$version","assets":[{"name":"notes.txt","size":1,"browser_download_url":"x"},{"name":"NotesChat-$version.apk","size":${apk.size},"digest":"sha256:$sha","browser_download_url":"$url"}]}"""

    private fun updates(json: String, code: Int = 200, problem: String? = null) = Updates(context, CoroutineScope(Dispatchers.Unconfined), open = { url ->
        asked += url
        if (json.isEmpty()) throw IOException("no internet")
        object : HttpURLConnection(URI(url).toURL()) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode() = code
            override fun getInputStream() = ByteArrayInputStream(if (url.endsWith(".apk")) apk else json.toByteArray())
        }
    }, problem = { _, _ -> problem })

    @Test fun `versions are compared as numbers`() {
        for ((new, old) in listOf("0.40" to "0.39", "0.100" to "0.39", "1.0" to "0.99", "0.39.1" to "0.39")) {
            assertTrue("$new > $old", Updates.isNewer(new, old))
            assertEquals(false, Updates.isNewer(old, new))
        }
        assertEquals(false, Updates.isNewer("0.39", "0.39"))
    }

    @Test fun `only an APK from the release page of the app counts`() {
        assertEquals("99.0", Updates.parse(json("99.0"))?.version)
        assertNull(Updates.parse(json("99.0", url = "https://example.com/NotesChat-99.0.apk")))
        assertNull(Updates.parse(json("99.0", sha = "")))
        assertNull(Updates.parse("""{"tag_name":"v99.0","assets":[]}"""))
        assertNull(Updates.parse("<html>"))
    }

    @Test fun `without a newer version nothing is downloaded`() {
        for (version in listOf(updates("").installed, "0.1")) {
            asked.clear()
            val updates = updates(json(version))
            updates.update() // Before any check.
            assertEquals(emptyList<String>(), asked)
            updates.check()
            assertEquals(UpdateState.UpToDate, updates.state.value)
            updates.update()
            assertEquals(UpdateState.UpToDate, updates.state.value)
            assertEquals(1, asked.size)
        }
    }

    @Test fun `a newer version is downloaded after a tap, and only once`() {
        val updates = updates(json("99.0"))
        updates.check()
        assertEquals(1, asked.size)
        assertEquals("99.0", (updates.state.value as UpdateState.Available).release.version)
        updates.update()
        val ready = updates.state.value as UpdateState.Ready
        assertEquals("content", ready.install.data!!.scheme)
        assertEquals("application/vnd.android.package-archive", ready.install.type)
        assertTrue(File(context.cacheDir, "updates/NotesChat-99.0.apk").readBytes().contentEquals(apk))
        // The user cancelled the system dialog and taps Update again.
        updates.handedOver("note")
        updates.update()
        assertTrue(updates.state.value is UpdateState.Ready)
        assertEquals(2, asked.size)
    }

    @Test fun `a file that is damaged or signed by someone else is not installed`() {
        for (updates in listOf(updates(json("99.0", sha = "0".repeat(64))), updates(json("99.0"), problem = "other key"))) {
            updates.check()
            updates.update()
            assertTrue("${updates.state.value}", updates.state.value is UpdateState.Failed)
            assertEquals(0, File(context.cacheDir, "updates").listFiles().orEmpty().size)
        }
        // The real check refuses what is no app.
        val real = Updates(context, CoroutineScope(Dispatchers.Unconfined))
        assertEquals(UpdateState.Idle, real.state.value)
    }

    @Test fun `problems are said`() {
        for ((updates, text) in listOf(updates("") to "could not be reached", updates("{}", 403) to "in an hour", updates("{}", 500) to "code 500", updates("{}") to "no APK file yet")) {
            updates.check()
            assertTrue("${updates.state.value}", text in (updates.state.value as UpdateState.Failed).text)
        }
    }

    @Test fun `a release keeps what the page says`() =
        assertEquals(Release("99.0", "https://github.com/varun729/NotesChat/releases/download/v99.0/NotesChat-99.0.apk", apk.size.toLong(), sha), Updates.parse(json("99.0")))
}
