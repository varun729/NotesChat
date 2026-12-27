package dev.noteschat

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.SystemClock
import dev.noteschat.core.Log
import dev.noteschat.data.LogFiles
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Writes the app's log to its own storage, together with what Android knows about crashes. Removed with the app, and never backed up. */
class AppLogs(private val context: Context) {
    private val files = LogFiles(File(context.noBackupFilesDir, "logs"))
    @Volatile private var systemAt = -SYSTEM_EVERY

    val size get() = files.size
    fun delete() = files.delete()
    fun save(out: OutputStream) = files.zip(out, mapOf("system.txt" to system(5000)))

    fun start() {
        Log.sink = Log.Sink { level, tag, text, error ->
            when (level) {
                'E' -> android.util.Log.e(tag, text, error)
                'W' -> android.util.Log.w(tag, text, error)
                else -> android.util.Log.println(if (level == 'I') android.util.Log.INFO else android.util.Log.DEBUG, tag, text)
            }
            files.write(level, tag, text, error)
            if (level == 'E') addSystem()
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { files.write('F', "Crash", "In thread ${t.name}", e) }
            previous?.uncaughtException(t, e)
        }
        thread(name = "logs") {
            val app = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
            Log.i("App", "Started: version ${app?.versionName} (${app?.longVersionCode}), ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.DISPLAY}")
            runCatching { endings() }
        }
    }

    /** Whether the last end of the app may have come from its use of memory. If Android does not say, the answer is yes. */
    fun mayHaveRunOutOfMemory(): Boolean {
        val last = try {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()?.reason
        } catch (_: RuntimeException) {
            null
        }
        return last !in setOf(
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED, ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED, ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
        )
    }

    /** Why Android ended the app the last few times: a native crash or a lack of memory leaves no other trace. */
    private fun endings() {
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        Log.i("App", "Memory: ${memory.availMem / MB} of ${memory.totalMem / MB} MB free, low is ${memory.threshold / MB}. Storage: ${context.filesDir.usableSpace / MB} MB free")
        manager.getHistoricalProcessExitReasons(null, 0, 3).forEach { e ->
            val why = when (e.reason) {
                ApplicationExitInfo.REASON_CRASH -> "crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
                ApplicationExitInfo.REASON_ANR -> "not responding"
                ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "ended by the user or an update"
                else -> "reason ${e.reason}"
            }
            Log.i("App", "Ended at ${Instant.ofEpochMilli(e.timestamp).atZone(ZoneId.systemDefault()).toLocalDateTime()}: $why, status ${e.status}, ${e.rss / 1024} MB, ${e.description}")
        }
    }

    /** The model's runtime writes its own errors only to Android's log. An app can read its own part of that. */
    private fun addSystem() {
        val now = SystemClock.elapsedRealtime()
        if (now - systemAt < SYSTEM_EVERY) return
        systemAt = now
        thread(name = "system log") { runCatching { files.write('I', "System", system(200), null) } }
    }

    private fun system(lines: Int): String = try {
        val process = ProcessBuilder("logcat", "-d", "-t", "$lines").redirectErrorStream(true).start()
        process.inputStream.bufferedReader().use { it.readText() }.also { process.waitFor(5, TimeUnit.SECONDS) }
    } catch (e: Exception) {
        "Not available: $e"
    }

    private companion object {
        const val MB = 1_000_000L
        const val SYSTEM_EVERY = 30_000L
    }
}
