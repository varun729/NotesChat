package dev.noteschat.ui

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.noteschat.data.UpdateState
import dev.noteschat.data.Updates

/** Checks first. *Update* works only if there is a newer version. */
@Composable
internal fun UpdateDialog(updates: Updates, onClose: () -> Unit) {
    val state by updates.state.collectAsState()
    val context = LocalContext.current
    val close = {
        updates.stop()
        onClose()
    }
    LaunchedEffect(Unit) { if (updates.state.value == UpdateState.Idle) updates.check() }
    LaunchedEffect(state is UpdateState.Ready) {
        val ready = state as? UpdateState.Ready ?: return@LaunchedEffect
        updates.handedOver(
            try {
                context.startActivity(ready.install)
                "Downloaded. Android now asks you to confirm. If it did not, tap Update again."
            } catch (_: ActivityNotFoundException) {
                "This phone has no app that installs APK files."
            },
        )
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Check for updates") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("You have version ${updates.installed}.")
                when (val s = state) {
                    UpdateState.Idle, UpdateState.Checking -> Text("Checking…")
                    UpdateState.UpToDate -> Text("This is the newest version.")
                    is UpdateState.Available -> {
                        Text("Version ${s.release.version} is available (${size(s.release.size)}).")
                        Text(
                            s.note ?: "Your notes, chat and settings stay. The first time, Android asks you to allow installing apps from Notes Chat.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    is UpdateState.Downloading -> {
                        Text("Downloading version ${s.release.version}…")
                        LinearProgressIndicator(progress = { s.share }, modifier = Modifier.fillMaxWidth())
                    }
                    is UpdateState.Ready -> Text("Downloaded.")
                    is UpdateState.Failed -> Text(s.text, color = MaterialTheme.colorScheme.error)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = updates::update, enabled = state is UpdateState.Available) { Text("Update") }
                    OutlinedButton(
                        onClick = { updates.check() },
                        enabled = state is UpdateState.UpToDate || state is UpdateState.Failed || state is UpdateState.Available,
                    ) { Text("Check again") }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

private fun size(bytes: Long) = "%.0f MB".format(bytes / 1e6)
