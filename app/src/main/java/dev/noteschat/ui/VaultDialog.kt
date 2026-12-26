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
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.noteschat.ChatController
import java.io.File

/** Shown in place of the chat while the chosen vault can't be read. New notes must not end up somewhere else. */
@Composable
internal fun VaultLost(controller: ChatController, modifier: Modifier) {
    val vault by controller.vault.collectAsState()
    Column(modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Your vault can't be opened", style = MaterialTheme.typography.headlineSmall)
        Text("${vault?.let { File(it).name }.orEmpty()} may have been moved, or the permission was turned off. The chat comes back when the vault does. You can also choose another vault, which clears the chat.")
        VaultList(controller, current = null, onChoose = controller::useVault)
    }
}

/** Chooses the vault for all notes. Until then, they are kept in the app. */
@Composable
internal fun VaultDialog(controller: ChatController, onClose: () -> Unit) {
    val vault by controller.vault.collectAsState()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Obsidian vault") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    vault?.let { "Your notes are the files in ${File(it).name}. Choosing another vault clears the chat." }
                        ?: "Until you choose a vault, your notes are kept in the app. Choosing one clears the chat, and the app then offers to move your notes there.",
                )
                VaultList(controller, vault, onChoose = {
                    controller.useVault(it)
                    onClose()
                })
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun VaultList(controller: ChatController, current: String?, onChoose: (String) -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    var search by remember { mutableIntStateOf(0) }
    var found by remember { mutableStateOf<List<String>?>(null) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allowed = Environment.isExternalStorageManager()
    }
    LaunchedEffect(allowed, search) { if (allowed) found = controller.findVaults() }
    val vaults = found
    when {
        !allowed -> {
            Text(
                "To work on your vault's files, this app needs \"All files access\". Android opens that setting next. " +
                    "The app reads only the vault you choose.",
            )
            Button(onClick = {
                settings.launch(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", context.packageName, null)),
                )
            }) { Text("Open setting") }
        }
        vaults == null -> Text("Looking for vaults\u2026")
        vaults.isEmpty() -> {
            Text(
                "No vault was found in the phone's shared storage. Create one in Obsidian and keep it in device storage. " +
                    "A vault in Obsidian's own app storage can't be reached by other apps.",
            )
            OutlinedButton(onClick = { search++ }) { Text("Look again") }
        }
        else -> vaults.filter { it != current }.forEach { path ->
            Column(Modifier.fillMaxWidth().clickable { onChoose(path) }.padding(vertical = 8.dp)) {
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
