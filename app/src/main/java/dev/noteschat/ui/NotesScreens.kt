package dev.noteschat.ui

import android.content.Context
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.noteschat.R
import dev.noteschat.core.Created
import dev.noteschat.core.Note
import dev.noteschat.core.Recordings
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(notes: List<Note>, export: () -> String, onOpen: (Long) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) scope.launch {
            val saved = withContext(Dispatchers.IO) { write(context, uri, export) }
            Toast.makeText(context, if (saved) "Notes exported" else "The file could not be written", Toast.LENGTH_LONG).show()
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Notes") },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    TextButton(onClick = { save.launch("notes.md") }, enabled = notes.isNotEmpty()) { Text("Export") }
                },
            )
        },
    ) { padding ->
        if (notes.isEmpty()) {
            Text("No notes yet. Write something in the chat to start one.", Modifier.padding(padding).padding(24.dp))
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            items(notes, key = { it.id }) { note ->
                Column(Modifier.fillMaxWidth().clickable { onOpen(note.id) }.padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Text(note.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Recordings.describe(note.body), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(edited(note), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteScreen(note: Note, onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(note.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text(
                edited(note),
                Modifier.padding(bottom = 14.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            // Text and recordings, in the order of the note.
            val parts = remember(note.body) {
                note.lines.fold(mutableListOf<String>()) { parts, line ->
                    val joins = parts.isNotEmpty() && Recordings.names(line).isEmpty() && Recordings.names(parts.last()).isEmpty()
                    if (joins) parts[parts.lastIndex] += "\n" + line else parts += line
                    parts
                }
            }
            parts.forEach { part ->
                val words = Recordings.describe(part, "")
                if (words.isNotEmpty()) SelectionContainer { Text(words, style = MaterialTheme.typography.bodyLarge) }
                Recordings.names(part).forEach { LinkedRecording(it) }
                Recordings.time(part)?.let { Text(it, Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
internal fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back") }
}

private fun edited(note: Note): String = note.created?.let { "Created ${Created.describe(it)} \u00b7 " }.orEmpty() + "Updated " +
    DateUtils.getRelativeTimeSpanString(note.updatedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)

private fun write(context: Context, uri: Uri, export: () -> String): Boolean = try {
    val text = export()
    // "wt" also removes the rest of a longer file that was there before.
    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null
} catch (_: IOException) {
    false
} catch (_: RuntimeException) { // Other apps that store files can fail in their own ways.
    false
}
