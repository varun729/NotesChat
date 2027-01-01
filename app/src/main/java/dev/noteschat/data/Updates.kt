package dev.noteschat.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import dev.noteschat.core.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject

/** The newest version on the release page of the app. */
data class Release(val version: String, val url: String, val size: Long, val sha256: String)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState

    /** There is a newer version. This is the only state from which an update can start. */
    data class Available(val release: Release, val note: String? = null) : UpdateState
    data class Downloading(val release: Release, val share: Float) : UpdateState

    /** The file is complete and checked. Android asks the user before it installs it. */
    data class Ready(val release: Release, val install: Intent) : UpdateState
    data class Failed(val text: String) : UpdateState
}

/**
 * Looks for a newer version on GitHub and downloads it, both only when the user asks. Android itself installs a file
 * only if it has the same signature as this app. That is checked here too, so that the user gets a clear message.
 */
class Updates(
    private val context: Context,
    private val scope: CoroutineScope,
    private val open: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
    private val problem: (Context, File) -> String? = ::problemWith,
) {
    val installed: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    private val folder = File(context.cacheDir, "updates")
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private var job: Job? = null

    fun check() = start {
        _state.value = UpdateState.Checking
        val release = newest()
        Log.i(TAG, "Installed $installed, newest ${release.version}")
        _state.value = if (isNewer(release.version, installed)) UpdateState.Available(release) else {
            folder.deleteRecursively()
            UpdateState.UpToDate
        }
    }

    /** Does nothing unless a newer version was found. */
    fun update() {
        val release = (_state.value as? UpdateState.Available)?.release?.takeIf { isNewer(it.version, installed) } ?: return
        start {
            _state.value = UpdateState.Downloading(release, 0f)
            val file = File(folder, "NotesChat-${release.version}.apk")
            if (!file.isFile || hash(file) != release.sha256) download(release, file)
            problem(context, file)?.let {
                file.delete()
                throw Problem(it)
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.photos", file)
            _state.value = UpdateState.Ready(
                release,
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        }
    }

    /** The system dialog is open now. If the user cancels it, *Update* is there again and needs no second download. */
    fun handedOver(note: String) {
        (_state.value as? UpdateState.Ready)?.let { _state.value = UpdateState.Available(it.release, note) }
    }

    fun stop() {
        job?.cancel()
        _state.value = UpdateState.Idle
    }

    private class Problem(message: String) : Exception(message)

    private fun start(work: suspend CoroutineScope.() -> Unit) {
        val before = job
        before?.cancel()
        job = scope.launch {
            before?.join()
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Problem) {
                Log.w(TAG, "No update: ${e.message}")
                fail(e.message!!)
            } catch (e: IOException) {
                Log.e(TAG, "No update", e)
                fail("GitHub could not be reached, or the download broke off. Check the internet connection and the free storage.")
            }
        }
    }

    private fun CoroutineScope.fail(text: String) {
        ensureActive()
        _state.value = UpdateState.Failed(text)
    }

    private fun newest(): Release {
        val connection = connect(NEWEST)
        try {
            val code = connection.responseCode
            if (code == 403 || code == 429) throw Problem("GitHub allows no more checks for now. Try again in an hour.")
            if (code != 200) throw Problem("GitHub gave no answer about the newest version (code $code). Try again later.")
            return parse(connection.inputStream.use { it.readBytes().decodeToString() })
                ?: throw Problem("The newest version on the release page has no APK file yet. Try again in a few minutes.")
        } finally {
            connection.disconnect()
        }
    }

    private fun CoroutineScope.download(release: Release, file: File) {
        folder.deleteRecursively()
        folder.mkdirs()
        val part = File(folder, "part")
        val connection = connect(release.url)
        try {
            if (connection.responseCode != 200) throw Problem("GitHub did not send the file (code ${connection.responseCode}). Try again later.")
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            connection.inputStream.use { from ->
                part.outputStream().use { to ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        ensureActive()
                        val n = from.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > release.size) break
                        digest.update(buffer, 0, n)
                        to.write(buffer, 0, n)
                        _state.value = UpdateState.Downloading(release, done.toFloat() / release.size)
                    }
                }
            }
            if (done != release.size || hex(digest.digest()) != release.sha256) throw Problem("The download was not complete or was damaged. Try again.")
            if (!part.renameTo(file)) throw IOException("The file could not be renamed")
        } finally {
            part.delete()
            connection.disconnect()
        }
    }

    private fun connect(url: String) = open(url).apply {
        connectTimeout = 15_000
        readTimeout = 20_000
        setRequestProperty("User-Agent", "NotesChat")
    }

    companion object {
        private const val TAG = "Updates"
        private const val APK = "application/vnd.android.package-archive"
        private const val NEWEST = "https://api.github.com/repos/varun729/NotesChat/releases/latest"
        private const val FILES = "https://github.com/varun729/NotesChat/releases/download/"

        /** Null if the release has no APK file that can be checked. */
        fun parse(json: String): Release? = try {
            val release = JSONObject(json)
            val files = release.getJSONArray("assets")
            (0 until files.length()).map(files::getJSONObject).firstOrNull { it.getString("name").endsWith(".apk") }?.let {
                Release(
                    version = release.getString("tag_name").removePrefix("v"),
                    url = it.getString("browser_download_url"),
                    size = it.getLong("size"),
                    sha256 = it.optString("digest").removePrefix("sha256:").lowercase(),
                )
            }?.takeIf { it.url.startsWith(FILES) && Regex("\\d+(\\.\\d+)*").matches(it.version) && it.sha256.length == 64 && it.size in 1..500_000_000 }
        } catch (_: JSONException) {
            null
        }

        /** "0.100" is newer than "0.39". */
        fun isNewer(version: String, than: String): Boolean {
            val (a, b) = listOf(version, than).map { v -> v.split(".").map { it.toIntOrNull() ?: 0 } }
            for (i in 0 until maxOf(a.size, b.size)) {
                val order = (a.getOrNull(i) ?: 0).compareTo(b.getOrNull(i) ?: 0)
                if (order != 0) return order > 0
            }
            return false
        }

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        private fun hash(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { from ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return hex(digest.digest())
        }

        private fun signers(info: PackageInfo) = info.signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet()

        /** Null if Android can install [file] over this app. */
        private fun problemWith(context: Context, file: File): String? {
            val packages = context.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val new = packages.getPackageArchiveInfo(file.path, flags) ?: return "The downloaded file is not an app that this phone can install."
            val own = packages.getPackageInfo(context.packageName, flags)
            return when {
                new.packageName != own.packageName -> "The downloaded file is another app, so it was deleted."
                signers(new).isEmpty() || signers(new) != signers(own) -> "The downloaded file is not signed with the key of this app, so it was deleted."
                new.longVersionCode <= own.longVersionCode -> "The downloaded file is not newer than this app."
                else -> null
            }
        }
    }
}
