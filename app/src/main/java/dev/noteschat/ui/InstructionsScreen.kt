package dev.noteschat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import dev.noteschat.core.WithInstructions

/** Shows the user's instructions. Adding a rule leaves the others alone; changing them is a separate step. */
@Composable
internal fun InstructionsScreen(
    saved: String,
    onAdd: (String) -> Boolean,
    canReorganise: Boolean,
    onReorganise: () -> Unit,
    onSave: (String) -> Unit,
    onBack: () -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    if (editing) EditInstructions(saved, onSave, onBack = { editing = false })
    else Instructions(saved, onAdd, canReorganise, onReorganise, onEdit = { editing = true }, onBack)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Instructions(
    saved: String,
    onAdd: (String) -> Boolean,
    canReorganise: Boolean,
    onReorganise: () -> Unit,
    onEdit: () -> Unit,
    onBack: () -> Unit,
) {
    var rule by rememberSaveable { mutableStateOf("") }
    val full = !WithInstructions.fits(saved, rule)
    val colors = MaterialTheme.colorScheme
    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Instructions") },
                navigationIcon = { BackButton(onBack) },
                actions = { if (saved.isNotEmpty()) TextButton(onClick = onEdit) { Text("Edit all") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("The model follows these in every message.", color = colors.onSurfaceVariant)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (saved.isEmpty()) Text("No rules yet. Add the first one below.")
                saved.lines().filter { it.isNotEmpty() }.forEach { SelectionContainer { Text(it) } }
                if (saved.isNotEmpty()) {
                    OutlinedButton(onClick = onReorganise, enabled = canReorganise) { Text("Reorganise into a paragraph") }
                }
            }
            OutlinedTextField(
                value = rule,
                onValueChange = { rule = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Add a rule") },
                placeholder = { Text("Put all todo tasks in the note Todo tasks") },
                supportingText = {
                    Text(
                        if (full) "No room for this. Reorganise the rules or edit them first."
                        else "It goes below the others, which stay as they are.",
                    )
                },
                isError = full,
                maxLines = 5,
            )
            Button(onClick = { if (onAdd(rule)) rule = "" }, enabled = rule.isNotBlank() && !full) { Text("Add rule") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditInstructions(saved: String, onSave: (String) -> Unit, onBack: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(saved) }
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    val changed = WithInstructions.clean(text) != saved
    val tooLong = WithInstructions.clean(text).length > WithInstructions.MAX_CHARS
    val leave = { if (changed) askDiscard = true else onBack() }
    BackHandler(onBack = leave)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Edit instructions") },
                navigationIcon = { BackButton(leave) },
                actions = {
                    TextButton(
                        enabled = changed && !tooLong,
                        onClick = {
                            onSave(text)
                            onBack()
                        },
                    ) { Text("Save") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            Text("Here you can change or remove any rule. Write one per line, or a paragraph.")
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 16.dp),
                placeholder = { Text("Put all todo tasks in the note Todo tasks") },
                isError = tooLong,
            )
            Text(
                if (tooLong) "Too long. Shorten it to ${WithInstructions.MAX_CHARS} characters or fewer."
                else "${WithInstructions.clean(text).length} of ${WithInstructions.MAX_CHARS} characters",
                Modifier.padding(top = 6.dp),
                color = if (tooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text("Leave without saving?") },
            text = { Text("Your changes to the instructions will be lost.") },
            confirmButton = { TextButton(onClick = onBack) { Text("Leave") } },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("Keep editing") } },
        )
    }
}
