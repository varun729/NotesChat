package dev.noteschat.ui

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.noteschat.ChatController
import java.io.File

/** Chooses between an Obsidian vault and the notes inside this app. */
@Composable
fun VaultDialog(controller: ChatController, onClose: () -> Unit) {
    val context = LocalContext.current
    val vault by controller.vault.collectAsState()
    var allowed by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    var found by remember { mutableStateOf<List<String>?>(null) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allowed = Environment.isExternalStorageManager()
    }
    LaunchedEffect(allowed) { if (allowed) found = controller.findVaults() }

    fun choose(path: String?) {
        controller.useVault(path)
        onClose()
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Obsidian vault") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val vaults = found
                when {
                    vault != null -> Text("Your notes are the files in ${File(vault!!).name}.")
                    !allowed -> Text(
                        "To work on your vault's files, this app needs \"All files access\". Android opens that setting next. " +
                            "The app reads only the vault you choose.",
                    )
                    vaults == null -> Text("Looking for vaults…")
                    vaults.isEmpty() -> Text(
                        "No vault was found in the phone's shared storage. A vault kept in Obsidian's own app storage " +
                            "can't be reached by other apps. In Obsidian, move it to device storage first.",
                    )
                    else -> {
                        Text("Choose a vault. This clears the current chat. Notes already saved in this app stay here and are not copied.")
                        vaults.forEach { path ->
                            Column(Modifier.fillMaxWidth().clickable { choose(path) }.padding(vertical = 8.dp)) {
                                Text(File(path).name, fontWeight = FontWeight.SemiBold)
                                Text(
                                    path.removePrefix(Environment.getExternalStorageDirectory().path + "/"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                vault != null -> TextButton(onClick = { choose(null) }) { Text("Stop using it") }
                !allowed -> TextButton(onClick = {
                    settings.launch(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", context.packageName, null)),
                    )
                }) { Text("Open setting") }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}
