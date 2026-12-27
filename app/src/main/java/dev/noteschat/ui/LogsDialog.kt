package dev.noteschat.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.noteschat.ChatController
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Saves a copy of the logs, or deletes them. */
@Composable
internal fun LogsDialog(controller: ChatController, onClose: () -> Unit) {
    val state by controller.logs.collectAsState()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) controller.saveLogs(uri)
    }
    LaunchedEffect(Unit) { controller.checkLogs() }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Logs") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("They help to find out what went wrong. The app keeps the newest 100 MB and sends them nowhere. Uninstalling the app deletes them.")
                Text("They contain your messages and parts of your notes and calendar, so share a copy only with someone you trust.")
                Text(state)
                Button(onClick = { save.launch("NotesChat-logs-${LocalDateTime.now().format(NAME)}.zip") }) { Text("Save a copy") }
                TextButton(onClick = controller::deleteLogs, contentPadding = PaddingValues(0.dp)) { Text("Delete logs") }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

private val NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")
