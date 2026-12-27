package dev.noteschat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.noteschat.ChatController
import dev.noteschat.llm.LocalModel

/** Chooses the model that answers. */
@Composable
internal fun ModelDialog(controller: ChatController, onClose: () -> Unit) {
    val which by controller.which.collectAsState()
    var deleted by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Model") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LocalModel.entries.forEach { model ->
                    val here = remember(model, deleted) { controller.isDownloaded(model) && !(deleted && model == LocalModel.BOLT) }
                    fun choose() {
                        controller.useModel(model)
                        onClose()
                    }
                    Row(Modifier.fillMaxWidth().clickable { choose() }, verticalAlignment = Alignment.Top) {
                        RadioButton(selected = model == which, onClick = ::choose)
                        Column(Modifier.weight(1f).padding(top = 12.dp)) {
                            Text(model.title, fontWeight = FontWeight.SemiBold)
                            Text(
                                when (model) {
                                    LocalModel.GEMMA -> "By Google. Also writes down speech."
                                    LocalModel.BOLT -> "By NVIDIA, experimental. Sees less of long notes at once. For speech, the app switches to Gemma and back, which takes longer."
                                } + if (here) "" else " Download: ${"%.1f".format(controller.sizeOf(model) / 1e9)} GB.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (here && model == LocalModel.BOLT && model != which) TextButton(
                                onClick = {
                                    controller.deleteModel(model)
                                    deleted = true
                                },
                                contentPadding = PaddingValues(0.dp),
                            ) { Text("Delete the download") }
                        }
                    }
                }
                val reasoning by controller.reasoning.collectAsState()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Reasoning", fontWeight = FontWeight.SemiBold)
                        Text(
                            "The model thinks before it handles a message. Replies take longer.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = reasoning, onCheckedChange = controller::useReasoning, modifier = Modifier.semantics { contentDescription = "Reasoning" })
                }
                if (which == LocalModel.GEMMA) {
                    val precise by controller.precise.collectAsState()
                    val busy by controller.busy.collectAsState()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Exact numbers", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Without this, Gemma can get digits wrong in longer chats. It needs about 1.7 GB more memory. If the phone can't do it, the app switches it off.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(checked = precise, modifier = Modifier.semantics { contentDescription = "Exact numbers" }, enabled = !busy, onCheckedChange = {
                            controller.usePrecise(it)
                            onClose()
                        })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}
