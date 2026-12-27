package dev.noteschat.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import dev.noteschat.core.Log
import dev.noteschat.data.YouTube
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "YouTube"

/** The first step towards music: it signs in and lists playlists. The permission asked for can only read. */
@Composable
internal fun YouTubeDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val print = remember { fingerprint(context) }
    // Google may answer after the dialog is closed, and then there is nothing left to show it in.
    var open by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { open = false } }

    fun list(result: AuthorizationResult) {
        val token = result.accessToken
        if (token == null) {
            state = "Google gave no permission."
            return
        }
        busy = true
        state = "Looking at your playlists…"
        scope.launch {
            state = try {
                val (lists, all) = withContext(Dispatchers.IO) { YouTube().playlists(token) }
                Log.i(TAG, "$all playlists")
                "It works. You have $all playlists" + if (lists.isEmpty()) "." else ":\n" + lists.joinToString("\n") { "• ${it.title} (${it.songs})" }
            } catch (e: YouTube.Problem) {
                Log.w(TAG, e.message.orEmpty())
                e.message.orEmpty()
            }
            busy = false
        }
    }

    fun failed(e: Exception) {
        val code = (e as? ApiException)?.statusCode
        Log.w(TAG, "The sign-in failed with code $code")
        state = when (code) {
            CommonStatusCodes.CANCELED -> "You cancelled the sign-in."
            CommonStatusCodes.NETWORK_ERROR -> "Google could not be reached. Check the internet connection."
            CommonStatusCodes.DEVELOPER_ERROR -> "Google does not know this app yet. Compare the two values below with your Android client in Google Cloud. A new client can take some minutes to work."
            else -> "The sign-in did not work (code $code). If you have just set it up, wait a few minutes and try again."
        }
        busy = false
    }

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK && result.data == null) {
            state = "The sign-in was not finished."
            busy = false
        } else try {
            list(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data))
        } catch (e: ApiException) {
            failed(e)
        }
    }

    fun connect() {
        busy = true
        state = "Asking Google…"
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/youtube.readonly"))).build()
        Identity.getAuthorizationClient(context).authorize(request)
            .addOnSuccessListener { result ->
                if (!open) return@addOnSuccessListener
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) ask.launch(IntentSenderRequest.Builder(pending.intentSender).build()) else list(result)
            }
            .addOnFailureListener { if (open) failed(it) }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("YouTube Music") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("This is a first test. It signs in with Google and lists your playlists. It can only read, and the app does not store the sign-in.")
                if (state.isNotEmpty()) SelectionContainer { Text(state) }
                Button(onClick = ::connect, enabled = !busy) { Text("Connect and list playlists") }
                Text("Set up once", fontWeight = FontWeight.SemiBold)
                Text("Google Cloud asks for these two values when you create an Android client:")
                Value("Package name", context.packageName)
                Value("SHA-1 certificate fingerprint", print)
                TextButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://myaccount.google.com/connections")))
                }, contentPadding = PaddingValues(0.dp)) { Text("Take the permission back at Google") }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun Value(name: String, value: String) {
    val context = LocalContext.current
    Column {
        Text(name, fontWeight = FontWeight.SemiBold)
        SelectionContainer { Text(value) }
        TextButton(onClick = {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(name, value))
        }, contentPadding = PaddingValues(0.dp)) { Text("Copy") }
    }
}

/** Of the key that signed the app on this phone, which is what Google checks. */
private fun fingerprint(context: Context): String = try {
    val signer = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners.first()
    MessageDigest.getInstance("SHA-1").digest(signer.toByteArray()).joinToString(":") { "%02X".format(it) }
} catch (_: Exception) {
    "Not available"
}
