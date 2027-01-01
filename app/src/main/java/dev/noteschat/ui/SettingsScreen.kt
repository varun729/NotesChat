package dev.noteschat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.noteschat.ChatController

private enum class Shown { VAULT, MODEL, BACKUP, LOGS, YOUTUBE, UPDATE }

/** What is set once and then rarely needed, so that the menu stays short. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(controller: ChatController, onInstructions: () -> Unit, onNames: () -> Unit, onBack: () -> Unit) {
    val instructions by controller.instructions.collectAsState()
    val which by controller.which.collectAsState()
    val vault by controller.vault.collectAsState()
    val busy by controller.busy.collectAsState()
    var shown by rememberSaveable { mutableStateOf<Shown?>(null) }
    val before = remember { which }
    BackHandler(onBack = onBack)
    // Another model may have to be downloaded, which the chat screen offers.
    LaunchedEffect(which) { if (which != before) onBack() }
    when (shown) {
        Shown.VAULT -> VaultDialog(controller, onClose = { shown = null })
        Shown.MODEL -> ModelDialog(controller) { shown = null }
        Shown.BACKUP -> BackupDialog(controller) { shown = null }
        Shown.LOGS -> LogsDialog(controller) { shown = null }
        Shown.YOUTUBE -> YouTubeDialog { shown = null }
        Shown.UPDATE -> UpdateDialog(controller.updates) { shown = null }
        null -> Unit
    }
    Scaffold(topBar = { TopAppBar(title = { Text("Settings") }, navigationIcon = { BackButton(onBack) }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Setting("Instructions", if (instructions.isBlank()) "No rules yet" else "Your rules for every message", onClick = onInstructions)
                Setting("Family and Friends", "Names, spelt right when you speak", onClick = onNames)
                Setting("Obsidian vault", vault?.trimEnd('/')?.substringAfterLast('/') ?: "None. Your notes are kept in the app", enabled = !busy) { shown = Shown.VAULT }
                Setting("Model: ${which.title}", "Reasoning, exact numbers, or another model", enabled = !busy) { shown = Shown.MODEL }
                Setting("Backup and Restore", "Instructions, names and settings, for a new phone", enabled = !busy) { shown = Shown.BACKUP }
                Setting("Logs", "Save or delete what the app recorded about its work") { shown = Shown.LOGS }
                Setting("YouTube Music (test)", "Sign in and list your playlists") { shown = Shown.YOUTUBE }
                Setting("Check for updates", "Get the latest version from GitHub", enabled = !busy) { shown = Shown.UPDATE }
            }
            Text(
                "Version ${controller.updates.installed}",
                Modifier.fillMaxWidth().padding(vertical = 16.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Setting(title: String, about: String, enabled: Boolean = true, onClick: () -> Unit) = ListItem(
    headlineContent = { Text(title) },
    supportingContent = { Text(about) },
    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
    modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick).alpha(if (enabled) 1f else 0.4f),
)
