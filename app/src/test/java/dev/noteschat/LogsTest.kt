package dev.noteschat

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.noteschat.core.Log
import dev.noteschat.data.LogFiles
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val folder = File(app.cacheDir, "test-logs")

    private fun unzip(bytes: ByteArray): Map<String, String> = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes().decodeToString() }
    }

    private fun LogFiles.read() = ByteArrayOutputStream().also { zip(it) }.let { unzip(it.toByteArray()) }

    @Test fun `only the newest logs are kept, never more than the limit`() {
        var files = LogFiles(folder, max = 10_000, parts = 5)
        for (i in 1..1000) {
            files.write('I', "Test", "line $i", null)
            assertTrue(files.size <= 10_000)
            if (i % 300 == 0) files = LogFiles(folder, max = 10_000, parts = 5) // As after a restart.
        }
        val text = files.read().toSortedMap().values.joinToString("")
        assertTrue("line 1000\n" in text && "line 900\n" in text)
        assertFalse("line 1\n" in text)
        // Nothing is missing or out of order in what is left.
        val numbers = Regex("line (\\d+)").findAll(text).map { it.groupValues[1].toInt() }.toList()
        assertEquals((numbers.first()..1000).toList(), numbers)
        assertTrue(files.size > 7_000)
    }

    @Test fun `errors come with their cause, and huge entries are cut`() {
        val files = LogFiles(folder)
        files.write('E', "Test", "It failed", IllegalStateException("outer", RuntimeException("the real reason")))
        files.write('I', "Test", "x".repeat(50_000), null)
        val text = files.read().values.single()
        assertTrue("E/Test: It failed" in text && "the real reason" in text)
        assertTrue(text.length < 30_000 && "(50000 characters)" in text)
        files.delete()
        assertEquals(0, files.size)
        files.write('I', "Test", "again", null)
        assertTrue("again" in files.read().values.single())
    }

    @Test fun `the app logs from its start into storage that is not backed up`() {
        val logs = AppLogs(app)
        val before = Log.sink
        try {
            logs.start()
            Log.i("Test", "hello from the app")
            val zip = unzip(ByteArrayOutputStream().also(logs::save).toByteArray())
            assertTrue(zip.values.any { "hello from the app" in it })
            assertTrue("system.txt" in zip)
            assertTrue(File(app.noBackupFilesDir, "logs").listFiles()!!.isNotEmpty())
            Log.sink = Log.Sink { _, _, _, _ -> error("disk full") }
            Log.i("Test", "a failing log does no harm")
        } finally {
            Log.sink = before
        }
    }
}
