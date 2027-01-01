package dev.noteschat.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.noteschat.ChatController
import java.time.LocalDate

/** Saves the instructions, names and settings to a file for another phone, and brings them back from it. */
@Composable
internal fun BackupDialog(controller: ChatController, onClose: () -> Unit) {
    val state by controller.backupState.collectAsState()
    val found by controller.foundBackup.collectAsState()
    val vault by controller.vault.collectAsState()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) controller.saveBackup(uri) }
    // Some file apps don't know the type of the file, so all files can be chosen.
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) controller.openBackup(uri) }
    LaunchedEffect(Unit) { controller.startBackup() }
    found?.let { backup ->
        AlertDialog(
            onDismissRequest = controller::dropBackup,
            title = { Text("Restore this backup?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("It was made on ${backup.made} and has ${count(backup.ruleCount, "instruction")}, ${count(backup.nameCount, "name")} and the settings.")
                    if (backup.instructions.isNotEmpty()) Text(backup.instructions)
                    Text("Instructions and names that are on this phone already stay. Only what is missing is added.")
                }
            },
            confirmButton = { TextButton(onClick = controller::restoreBackup) { Text("Restore") } },
            dismissButton = { TextButton(onClick = controller::dropBackup) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Backup and Restore") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("For a new phone. The file holds your instructions, the names of family and friends, and the settings. It does not hold the chat.")
                Text(
                    if (vault != null) "Your notes, photos and recordings are in your Obsidian vault. Copy that folder to the new phone yourself."
                    else "Your notes are not in the file. Choose an Obsidian vault first, so that you can copy them to the new phone as a folder.",
                )
                Button(onClick = { save.launch("NotesChat-backup-${LocalDate.now()}.json") }) { Text("Save a backup") }
                OutlinedButton(onClick = { open.launch(arrayOf("*/*")) }) { Text("Restore from a file") }
                if (state.isNotEmpty()) Text(state)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

private fun count(n: Int, thing: String) = if (n == 1) "1 $thing" else "$n ${thing}s"
