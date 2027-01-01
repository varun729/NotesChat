package dev.noteschat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Names the app should spell the user's way when it writes down speech. [found] come from the instructions and notes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NamesScreen(saved: String, found: List<String>, onSave: (String) -> Unit, onBack: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(saved) }
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    val leave = { if (text != saved) askDiscard = true else onBack() }
    BackHandler(onBack = leave)
    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text("Leave without saving?") },
            text = { Text("Your changes to the names will be lost.") },
            confirmButton = { TextButton(onClick = onBack) { Text("Leave") } },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("Keep editing") } },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Family and Friends") },
                navigationIcon = { BackButton(leave) },
                actions = {
                    TextButton(
                        onClick = {
                            onSave(text)
                            onBack()
                        },
                        enabled = text != saved,
                    ) { Text("Save") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("When you speak, these names are written exactly as you spell them here.")
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                label = { Text("Family, friends, places") },
                placeholder = { Text("One name per line") },
                minLines = 6,
            )
            val others = found.filter { name -> text.lines().none { it.trim().equals(name, ignoreCase = true) } }
            if (others.isNotEmpty()) {
                Text(
                    "Also used, from your instructions and notes about people: " + others.take(20).joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
