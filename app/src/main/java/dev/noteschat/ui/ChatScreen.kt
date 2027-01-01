package dev.noteschat.ui

import java.time.LocalDate
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.noteschat.ChatController
import dev.noteschat.ModelState
import dev.noteschat.Phone
import dev.noteschat.R
import dev.noteschat.core.AlarmForm
import dev.noteschat.core.Card
import dev.noteschat.core.Change
import dev.noteschat.core.Entry
import dev.noteschat.core.NoteSearch
import dev.noteschat.core.ProposalStatus
import dev.noteschat.core.Recordings
import dev.noteschat.core.WithInstructions
import dev.noteschat.data.ChatMessage
import dev.noteschat.data.canUndo
import dev.noteschat.data.PhoneCalendar
import dev.noteschat.llm.LocalModel
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    controller: ChatController,
    noteCount: Int,
    onNotes: () -> Unit,
    onInstructions: () -> Unit,
    onNames: () -> Unit,
    onTutorial: () -> Unit,
    onOpenNote: (Long) -> Unit,
) {
    val model by controller.model.collectAsState()
    val messages by controller.messages.collectAsState()
    val busy by controller.busy.collectAsState()
    val speed by controller.speed.collectAsState()
    val similar by controller.meaningState.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var askClear by remember { mutableStateOf(false) }
    val vaultOpen by controller.vaultOpen.collectAsState()
    val which by controller.which.collectAsState()
    val notice by controller.modelNotice.collectAsState()
    var showModel by rememberSaveable { mutableStateOf(false) }
    if (showModel) ModelDialog(controller) { showModel = false }
    var showCalendar by rememberSaveable { mutableStateOf(false) }
    val askCalendar by controller.askCalendar.collectAsState()
    if (showCalendar || askCalendar) CalendarDialog(controller) {
        showCalendar = false
        controller.calendarAsked()
    }
    var showYouTube by rememberSaveable { mutableStateOf(false) }
    if (showYouTube) YouTubeDialog { showYouTube = false }
    var showLogs by rememberSaveable { mutableStateOf(false) }
    if (showLogs) LogsDialog(controller) { showLogs = false }
    var showBackup by rememberSaveable { mutableStateOf(false) }
    if (showBackup) BackupDialog(controller) { showBackup = false }
    var showBackground by rememberSaveable { mutableStateOf(false) }
    if (showBackground) BackgroundDialog {
        showBackground = false
        controller.dismissBackgroundHint()
    }
    var showVault by remember { mutableStateOf(false) }
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {} // The app works the same without it.
    LaunchedEffect(model is ModelState.Ready) {
        if (model is ModelState.Ready && controller.asksToNotify()) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Notes Chat") },
                actions = {
                    TextButton(onClick = onNotes) { Text(if (noteCount == 1) "1 note" else "$noteCount notes") }
                    IconButton(onClick = { menu = true }) {
                        Icon(painterResource(R.drawable.ic_more), contentDescription = "More")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        speed?.let {
                            DropdownMenuItem(text = { Text(it) }, onClick = { menu = false }, enabled = false)
                        }
                        DropdownMenuItem(
                            text = { Text("Tutorial") },
                            onClick = {
                                menu = false
                                onTutorial()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Instructions") },
                            onClick = {
                                menu = false
                                onInstructions()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Names for speech") },
                            onClick = {
                                menu = false
                                onNames()
                            },
                        )
                        if (similar is ModelState.Missing) DropdownMenuItem(
                            text = { Text("Spot similar notes (165 MB)") },
                            onClick = {
                                menu = false
                                controller.downloadMeaning(allowMobileData = true)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Consolidate notes") },
                            onClick = {
                                menu = false
                                controller.consolidate()
                            },
                            enabled = model !is ModelState.Failed && model !is ModelState.Missing && model !is ModelState.Downloading && vaultOpen && !busy,
                        )
                        DropdownMenuItem(
                            text = { Text("Obsidian vault") },
                            enabled = !busy,
                            onClick = {
                                menu = false
                                showVault = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Calendar and reminders") },
                            enabled = !busy,
                            onClick = {
                                menu = false
                                showCalendar = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Model: ${which.title}") },
                            enabled = !busy,
                            onClick = {
                                menu = false
                                showModel = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Back up and restore") },
                            enabled = !busy,
                            onClick = {
                                menu = false
                                showBackup = true
                            },
                        )
                        if (Phone.isXiaomi) DropdownMenuItem(
                            text = { Text("Keep the app running") },
                            onClick = {
                                menu = false
                                showBackground = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("YouTube Music (test)") },
                            onClick = {
                                menu = false
                                showYouTube = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Logs") },
                            onClick = {
                                menu = false
                                showLogs = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Clear chat") },
                            enabled = messages.isNotEmpty() && !busy,
                            onClick = {
                                menu = false
                                askClear = true
                            },
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            when (val state = model.takeIf { vaultOpen }) {
                null -> VaultLost(controller, Modifier.weight(1f).fillMaxWidth())
                is ModelState.Missing, is ModelState.Downloading ->
                    Setup(state, controller, Modifier.weight(1f).fillMaxWidth())
                else -> {
                    Messages(messages, busy, controller, onOpenNote, Modifier.weight(1f).fillMaxWidth(), loading = state !is ModelState.Ready)
                    ModelLine(state, onRetry = controller::onForeground)
                    notice?.let { NoticeLine(it, controller::dismissModelNotice) }
                    val hint by controller.backgroundHint.collectAsState()
                    if (hint) BackgroundLine(onShow = { showBackground = true }, onDismiss = controller::dismissBackgroundHint)
                    LeftNotesLine(controller, busy)
                    if (state is ModelState.Ready) MeaningLine(controller)
                    if (state is ModelState.Ready) CalendarLine(controller)
                    Composer(ready = state !is ModelState.Failed, loading = state !is ModelState.Ready, busy, controller)
                }
            }
        }
    }

    if (showVault) VaultDialog(controller, onClose = { showVault = false })
    if (askClear) {
        AlertDialog(
            onDismissRequest = { askClear = false },
            title = { Text("Clear chat?") },
            text = { Text("This deletes the conversation, including any changes still waiting for an answer. Your notes and calendar entries stay.") },
            confirmButton = {
                TextButton(onClick = {
                    askClear = false
                    controller.clearChat()
                }) { Text("Clear chat") }
            },
            dismissButton = { TextButton(onClick = { askClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Setup(state: ModelState, controller: ChatController, modifier: Modifier) {
    var mobileData by rememberSaveable { mutableStateOf(false) }
    val which by controller.which.collectAsState()
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Your notes stay on this phone", style = MaterialTheme.typography.headlineSmall)
        Text(
            "${which.title} reads and files your notes here, with no server involved. " +
                "It is a one-time ${"%.1f".format(controller.modelSize / 1e9)} GB download, and 165 MB for a small model that spots similar notes. After that the app works offline.",
        )
        if (controller.hasLowMemory) {
            Text(
                "This phone has less than 12 GB of memory, which Google recommends for this model. " +
                    "It may load slowly, or Android may close the app.",
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (state is ModelState.Downloading) {
            val done = state.bytes.toFloat() / controller.modelSize
            LinearProgressIndicator(progress = { done }, modifier = Modifier.fillMaxWidth())
            Text(state.note ?: "%.2f of %.2f GB".format(state.bytes / 1e9, controller.modelSize / 1e9))
            Text("You can leave the app while this runs.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = controller::cancelDownload) { Text("Cancel download") }
        } else {
            (state as? ModelState.Missing)?.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Allow mobile data", Modifier.weight(1f))
                Switch(checked = mobileData, onCheckedChange = { mobileData = it }, modifier = Modifier.semantics { contentDescription = "Allow mobile data" })
            }
            Button(onClick = { controller.download(mobileData) }) { Text("Download model") }
            if (which != LocalModel.GEMMA) TextButton(onClick = { controller.useModel(LocalModel.GEMMA) }) { Text("Use ${LocalModel.GEMMA.title} instead") }
        }
    }
}

@Composable
internal fun ModelLine(state: ModelState, onRetry: () -> Unit) {
    when (state) {
        is ModelState.Loading, ModelState.Checking -> Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            // It moves once a second, because drawing takes time from the model.
            val usual = (state as? ModelState.Loading)?.takeIf { !it.first }?.usual ?: 0
            var seconds by remember(state) { mutableIntStateOf(0) }
            LaunchedEffect(state) {
                while (usual > 0 && seconds < usual) {
                    delay(1000)
                    seconds++
                }
            }
            if (usual > 0) LinearProgressIndicator(progress = { minOf(seconds.toFloat() / usual, 0.95f) }, modifier = Modifier.fillMaxWidth())
            Text(
                (if (state is ModelState.Loading && state.first) "Preparing the model for this phone. Later loads are shorter." else if (usual > 0) "Loading the model, usually about $usual seconds." else "Loading the model.") +
                    " You can already write or speak.",
                Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is ModelState.Failed -> Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "The model did not load: ${state.error}",
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 4,
            )
            TextButton(onClick = onRetry) { Text("Try again") }
        }
        else -> Unit
    }
}

@Composable
private fun NoticeLine(text: String, onDismiss: () -> Unit) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onDismiss) { Text("OK") }
    }
}

/** Some phones close every app that the user has left, and then the model has to load again. */
@Composable
private fun BackgroundLine(onShow: () -> Unit, onDismiss: () -> Unit) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("This phone may close the app when you leave it, and then the model loads again.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onShow) { Text("Change that") }
        TextButton(onClick = onDismiss) { Text("Not now") }
    }
}

@Composable
private fun BackgroundDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Keep the app running") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Xiaomi phones close apps in the background to save power. Two settings on the app's page allow this one to stay:")
                Text("1. Switch on \"Autostart\" (on some versions \"Background autostart\").")
                Text("2. Under \"Battery saver\", choose \"No restrictions\".")
                Text("The names can differ a little. The model keeps several GB of memory while it is loaded, so the phone may still close the app when memory runs out.")
            }
        },
        confirmButton = { TextButton(onClick = { runCatching { context.startActivity(Phone.settings(context)) } }) { Text("Open settings") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/** After a vault is chosen, offers to move the notes that were kept in the app until then. */
@Composable
private fun LeftNotesLine(controller: ChatController, busy: Boolean) {
    val count by controller.leftNotes.collectAsState()
    if (count == 0) return
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (count == 1) "1 note is still in the app, not in your vault." else "$count notes are still in the app, not in your vault.",
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = controller::moveLeftNotes, enabled = !busy) { Text("Move to vault") }
    }
}

/** Offers the small model for similar meanings, and shows its download. Nothing else waits for it. */
@Composable
private fun MeaningLine(controller: ChatController) {
    val state by controller.meaningState.collectAsState()
    val offer by controller.offerMeaning.collectAsState()
    val colors = MaterialTheme.colorScheme
    val current = state
    when {
        current is ModelState.Downloading -> Text(
            "Downloading the model for similar notes: " + (current.note ?: "%.0f of %.0f MB".format(current.bytes / 1e6, controller.meaningSize / 1e6)),
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        current is ModelState.Missing && (offer || current.error != null) -> Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(
                current.error ?: "Spot notes that say the same in other words, also across Hindi and English. One 165 MB download, used only on this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = if (current.error != null) colors.error else colors.onSurfaceVariant,
            )
            Row {
                TextButton(onClick = { controller.downloadMeaning(allowMobileData = true) }) { Text(if (current.error != null) "Try again" else "Download") }
                if (current.error == null) TextButton(onClick = controller::declineMeaning) { Text("Not now") }
            }
        }
    }
}

@Composable
internal fun Messages(
    messages: List<ChatMessage>,
    busy: Boolean,
    controller: ChatController,
    onOpenNote: (Long) -> Unit,
    modifier: Modifier,
    loading: Boolean = false,
) {
    if (messages.isEmpty()) {
        Column(modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
            Text("Write anything you want to keep", style = MaterialTheme.typography.titleLarge)
            Text("\"Plumber is coming Tuesday at 10\"")
            Text("\"When is the plumber coming?\"")
            Text("\"He moved it to 11\"")
            Text(
                "New text is saved right away. Changes and deletions wait for your confirmation. " +
                    "To set a lasting rule, start with \"from now on\".",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val kind by controller.kind.collectAsState()
    val list = rememberLazyListState()
    val last = messages.last()
    // The one being answered. A question about the calendar can come after it while it waits for the model.
    val open = messages.lastOrNull { !it.fromUser && it.text.isEmpty() && it.cards.isEmpty() } ?: last
    // "Undo" goes away by itself when its time is over.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(messages) {
        while (true) {
            now = System.currentTimeMillis()
            delay(30_000)
        }
    }
    // The list is reversed, so index 0 is the newest message and stays in view as it grows.
    LaunchedEffect(last.id) { list.animateScrollToItem(0) }
    LazyColumn(
        modifier = modifier,
        state = list,
        reverseLayout = true,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(messages.asReversed(), key = { it.id }) { message ->
            if (message.fromUser) Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // At the top of the chat there is nothing to separate it from.
                if (message.newTask && message.id != messages.first().id) TaskLine()
                UserMessage(message.text)
            }
            else Reply(message, waiting = if (busy && message.id == open.id) { if (loading) "Loading the model…" else kind?.status ?: "Thinking…" } else null, now, controller, onOpenNote)
        }
    }
}

/** What is above it was not known to the model when it answered what is below. */
@Composable
private fun TaskLine() {
    val color = MaterialTheme.colorScheme.outline
    Canvas(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(2.dp).semantics { contentDescription = "New task" }) {
        drawLine(
            color, Offset(1.dp.toPx(), center.y), Offset(size.width, center.y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 7.dp.toPx())),
        )
    }
}

@Composable
private fun UserMessage(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(
            modifier = Modifier.widthIn(max = 320.dp),
            shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            SelectionContainer { Text(text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) }
        }
    }
}

@Composable
private fun Reply(message: ChatMessage, waiting: String?, now: Long, controller: ChatController, onOpenNote: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (message.text.isNotEmpty()) SelectionContainer { Text(message.text) }
        else if (waiting != null) Text(waiting, color = MaterialTheme.colorScheme.onSurfaceVariant)
        message.cards.forEach { card ->
            when (card) {
                is Card.Added -> AddedCard(
                    card,
                    onOpen = { onOpenNote(card.noteId) },
                    onUndo = { controller.undo(message.id, card.id) }.takeIf { message.canUndo(card, now) },
                )
                is Card.Plan -> PlanCard(
                    card,
                    onOpen = onOpenNote,
                    onChoose = { i, chosen -> controller.choosePlanGroup(message.id, card.id, i, chosen) },
                    onConfirm = { controller.answerPlan(message.id, card.id, confirmed = true) },
                    onCancel = { controller.answerPlan(message.id, card.id, confirmed = false) },
                    onUndo = { controller.undoPlan(message.id, card.id) }.takeIf { message.canUndo(card, now) },
                )
                is Card.Unscheduled -> UnscheduledCard(
                    card,
                    open = controller.calendar.collectAsState().value.open,
                    onAdd = { controller.schedule(message.id, card.id) },
                    onSkip = { controller.skipSchedule(message.id, card.id) },
                )
                is Card.Duplicate -> DuplicateCard(
                    card,
                    onOpen = { onOpenNote(card.noteId) },
                    onAdd = { controller.addAgain(message.id, card.id) },
                )
                is Card.Similar -> SimilarCard(
                    card,
                    onOpen = { onOpenNote(card.noteId) },
                    onReplace = { controller.answerSimilar(message.id, card.id, replace = true) },
                    onKeep = { controller.answerSimilar(message.id, card.id, replace = false) },
                )
                is Card.Alarm -> AlarmCard(
                    card,
                    onSet = { controller.answerAlarm(message.id, card.id, set = true) },
                    onCancel = { controller.answerAlarm(message.id, card.id, set = false) },
                    onShow = controller::showAlarms,
                )
                is Card.Recording -> RecordingCard(
                    card,
                    onDelete = { controller.answerRecording(message.id, card.id, delete = true) },
                    onKeep = { controller.answerRecording(message.id, card.id, delete = false) },
                )
                is Card.Proposal -> ProposalCard(
                    card,
                    onConfirm = { controller.confirm(message.id, card.id) },
                    onCancel = { controller.decline(message.id, card.id) },
                )
            }
        }
    }
}

@Composable
private fun CardFrame(accent: Color, title: String, onOpen: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                title,
                if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier,
                color = accent,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.labelLarge,
            )
            content()
        }
    }
}

@Composable
private fun AddedCard(card: Card.Added, onOpen: () -> Unit, onUndo: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val instruction = card.noteId == WithInstructions.ID
    if (card.undone) {
        CardFrame(colors.onSurfaceVariant, if (instruction) "Instruction taken back" else "Taken back from ${card.noteTitle}") { Clip(card.text, struck = true) }
        return
    }
    val title = when {
        instruction -> "New instruction, from the next message"
        card.createdNote -> "New note: ${card.noteTitle}"
        else -> "Added to ${card.noteTitle}"
    } + if (card.entry != null) ", and in your calendar" else ""
    CardFrame(colors.tertiary, title, onOpen) {
        Clip(card.text)
        card.entry?.let { EntryText(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (onUndo != null) TextButton(onClick = onUndo, contentPadding = PaddingValues(0.dp)) { Text("Undo") }
            card.entry?.let { OpenEntry(it) }
        }
    }
}

/** The calendar entry as it is there, so that a misunderstood date is noticed. */
@Composable
private fun EntryText(entry: Entry) {
    val alert = when {
        entry.alertMinutes == null -> ". No alert"
        entry.allDay -> if (entry.alertMinutes == 6 * 60) ". Alert the day before at 6:00 pm" else ". Alert the day before at 9:00 am"
        entry.alertMinutes == 0 -> ". Alert at that time"
        else -> ". Alert ${entry.alertMinutes} minutes before"
    }
    Text(
        "${entry.title}: ${entry.whenText}${entry.endText?.let { " to $it" }.orEmpty()}$alert",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun OpenEntry(entry: Entry) {
    val context = LocalContext.current
    TextButton(
        onClick = {
            // In the calendar app that the user has chosen as default. Without one, Android asks.
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, PhoneCalendar.uri(entry.id)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "No calendar app was found.", Toast.LENGTH_LONG).show()
            }
        },
        contentPadding = PaddingValues(0.dp),
    ) { Text("Open in calendar") }
}

@Composable
private fun ProposalCard(card: Card.Proposal, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val change = card.change
    val deletes = change is Change.DeleteLines || change is Change.DeleteNote || change is Change.EventOnly && card.calendar.all { it.after == null }
    val instruction = change.noteId == WithInstructions.ID
    val title = when (change) {
        is Change.ReplaceLine -> if (instruction) "Change an instruction" else "Change a line in ${change.noteTitle}"
        is Change.DeleteLines -> if (instruction) "Delete instructions" else "Delete ${if (change.lines.size == 1) "a line" else "${change.lines.size} lines"} from ${change.noteTitle}"
        is Change.RenameNote -> "Rename note"
        is Change.RewriteInstructions -> "Reorganise the instructions"
        is Change.DeleteNote -> "Delete the note ${change.noteTitle}"
        is Change.EventOnly -> if (deletes) "Delete from your calendar" else "Change in your calendar"
    }
    CardFrame(if (deletes) colors.error else colors.primary, title) {
        if (card.reason.isNotEmpty()) Text(card.reason)
        when (change) {
            is Change.EventOnly -> Unit
            is Change.ReplaceLine -> {
                Clip(change.old.text.ifEmpty { "(empty line)" }, colors.error, struck = true, all = true)
                Clip(change.new, colors.tertiary, all = true)
            }
            is Change.DeleteLines -> change.lines.forEach {
                Clip(it.text.ifEmpty { "(empty line)" }, colors.error, struck = true, all = true)
            }
            is Change.RenameNote -> {
                Clip(change.noteTitle, colors.error, struck = true)
                Clip(change.newTitle, colors.tertiary)
            }
            is Change.DeleteNote -> Clip(change.body, colors.error)
            is Change.RewriteInstructions -> {
                Clip(change.old, colors.error, struck = true, all = true)
                Clip(change.new, colors.tertiary, all = true)
                val lost = remember(change) { NoteSearch.maybeLost(change.old, change.new) }
                if (lost.isNotEmpty() && card.status == ProposalStatus.PENDING) {
                    Text("Check before you change it. This may be missing from the new text:", fontWeight = FontWeight.SemiBold)
                    lost.forEach { Text(it) }
                }
            }
        }
        card.calendar.forEach { (before, after) ->
            Text(
                if (after == null) "Also removes from your calendar:".takeIf { change !is Change.EventOnly } ?: "This entry is only in the calendar:"
                else "In your calendar:",
                color = colors.onSurfaceVariant,
            )
            Clip("${before.title}, ${before.whenText}", colors.error, struck = true)
            after?.let { Clip("${it.title}, ${it.whenText}", colors.tertiary) }
        }
        when (card.status) {
            ProposalStatus.PENDING -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onConfirm,
                    colors = if (deletes) ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                    else ButtonDefaults.buttonColors(),
                ) { Text(if (deletes) "Delete" else "Change") }
                OutlinedButton(onClick = onCancel) { Text("Cancel") }
            }
            ProposalStatus.APPLIED -> Outcome(if (deletes) "Deleted" else "Changed")
            ProposalStatus.DECLINED -> Outcome("Cancelled. Nothing was changed.")
            ProposalStatus.OUTDATED -> Outcome(if (card.calendar.isEmpty()) "Not done, because the note changed after this was suggested. Ask again."
                else "Not done, because the note or the calendar entry changed after this was suggested. Ask again.")
        }
    }
}

@Composable
private fun PlanCard(
    card: Card.Plan,
    onOpen: (Long) -> Unit,
    onChoose: (Int, Boolean) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onUndo: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val pending = card.status == ProposalStatus.PENDING
    CardFrame(colors.primary, when {
        card.groups.isEmpty() -> "Move notes to the vault"
        pending -> "Plan: join these notes"
        else -> "Join notes"
    }) {
        if (card.move > 0 && pending) Text(
            if (card.move == 1) "First, 1 note moves from the app to the vault." else "First, ${card.move} notes move from the app to the vault.",
        )
        card.groups.forEachIndexed { i, group ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (pending) Checkbox(checked = group.chosen, onCheckedChange = { onChoose(i, it) })
                Column(Modifier.weight(1f).clickable { onOpen(group.keep) }.padding(vertical = 4.dp)) {
                    Text(group.title, fontWeight = FontWeight.SemiBold)
                    Text("takes in ${group.mergeTitles.joinToString(", ")}", color = colors.onSurfaceVariant)
                }
            }
        }
        if (pending) {
            val count = card.groups.count { it.chosen }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onConfirm, enabled = count > 0 || card.move > 0) {
                    val join = if (count == card.groups.size) "Join all" else "Join $count of ${card.groups.size}"
                    Text(if (card.move == 0) join else if (count == 0) "Move" else "Move and ${join.lowercase()}")
                }
                OutlinedButton(onClick = onCancel) { Text("Cancel") }
            }
        } else {
            Outcome(card.outcome)
            if (onUndo != null) TextButton(onClick = onUndo, contentPadding = PaddingValues(0.dp)) { Text("Undo") }
        }
    }
}

/** An entry that waits until the calendar is open in the calendar app. */
@Composable
private fun UnscheduledCard(card: Card.Unscheduled, open: Boolean, onAdd: () -> Unit, onSkip: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    CardFrame(colors.primary, if (card.status == ProposalStatus.APPLIED) "In your calendar" else "Not in your calendar yet") {
        if (card.status == ProposalStatus.APPLIED) EntryText(card.entry) else Text("${card.entry.title}: ${card.entry.whenText}")
        when (card.status) {
            ProposalStatus.PENDING -> {
                if (!open) {
                    Text("First open the calendar \"${Entry.NAME}\" in your calendar app.", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { openCalendarApp(context) }) { Text("Open calendar app") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (open) Button(onClick = onAdd) { Text("Add to calendar") } else OutlinedButton(onClick = onAdd) { Text("Add to calendar") }
                    TextButton(onClick = onSkip) { Text("Skip") }
                }
            }
            ProposalStatus.APPLIED -> OpenEntry(card.entry)
            ProposalStatus.DECLINED -> Outcome("Only in your notes")
            ProposalStatus.OUTDATED -> Outcome("That time has passed, so it is only in your notes.")
        }
    }
}

internal fun openCalendarApp(context: android.content.Context) = try {
    context.startActivity(PhoneCalendar.APP)
} catch (_: ActivityNotFoundException) {
    Toast.makeText(context, "No calendar app was found.", Toast.LENGTH_LONG).show()
}

@Composable
private fun DuplicateCard(card: Card.Duplicate, onOpen: () -> Unit, onAdd: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    CardFrame(colors.onSurfaceVariant, "Already in ${card.noteTitle}", onOpen) {
        Clip(card.text)
        when (card.status) {
            ProposalStatus.PENDING -> TextButton(onClick = onAdd, contentPadding = PaddingValues(0.dp)) { Text("Add it again") }
            ProposalStatus.APPLIED -> Outcome("Added again")
            else -> Outcome("Not added, because the note is gone.")
        }
    }
}

@Composable
private fun AlarmCard(card: Card.Alarm, onSet: () -> Unit, onCancel: () -> Unit, onShow: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    CardFrame(colors.primary, "Alarm") {
        Text(AlarmForm.describe(card, LocalDate.now()), style = MaterialTheme.typography.titleMedium)
        if (card.label.isNotEmpty()) Text(card.label)
        when (card.status) {
            ProposalStatus.PENDING -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onSet) { Text("Set alarm") }
                OutlinedButton(onClick = onCancel) { Text("Cancel") }
            }
            ProposalStatus.APPLIED -> {
                Outcome("Sent to the Clock app")
                TextButton(onClick = onShow, contentPadding = PaddingValues(0.dp)) { Text("Open Clock") }
            }
            ProposalStatus.DECLINED -> Outcome("Not set")
            ProposalStatus.OUTDATED -> Outcome("Not set. The time has passed, or the Clock app did not take it. Ask again to try once more.")
        }
    }
}

@Composable
private fun SimilarCard(card: Card.Similar, onOpen: () -> Unit, onReplace: () -> Unit, onKeep: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    CardFrame(colors.primary, "Similar to a line in ${card.noteTitle}", onOpen) {
        if (card.status == ProposalStatus.PENDING) {
            Text("You already had:", color = colors.onSurfaceVariant)
            Clip(card.old.text, all = true)
            Text("Replace it with:", color = colors.onSurfaceVariant)
            Clip(card.new, colors.tertiary, all = true)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onReplace) { Text("Replace") }
                OutlinedButton(onClick = onKeep) { Text("Keep both") }
            }
        } else {
            Clip(card.old.text, struck = card.status == ProposalStatus.APPLIED)
            Outcome(
                when (card.status) {
                    ProposalStatus.APPLIED -> "Replaced"
                    ProposalStatus.DECLINED -> "Both kept"
                    else -> "Not replaced, because one of the notes changed."
                },
            )
        }
    }
}

@Composable
private fun RecordingCard(card: Card.Recording, onDelete: () -> Unit, onKeep: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val photos = card.names.count(Recordings::isPhoto)
    val what = when {
        card.names.size == 1 -> if (photos == 1) "photo" else "recording"
        photos == 0 -> "${card.names.size} recordings"
        photos == card.names.size -> "$photos photos"
        else -> "${card.names.size} photos and recordings"
    }
    val one = card.names.size == 1
    CardFrame(colors.error, "Delete the $what too?") {
        if (card.status == ProposalStatus.PENDING) {
            Text(if (one) "No note uses it any more. It stays until you choose." else "No note uses them any more. They stay until you choose.")
            card.names.forEach { LinkedRecording(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onDelete,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
                ) { Text(if (one) "Delete $what" else "Delete them") }
                OutlinedButton(onClick = onKeep) { Text("Keep") }
            }
        } else {
            Outcome(
                when (card.status) {
                    ProposalStatus.APPLIED -> "Deleted"
                    ProposalStatus.DECLINED -> "Kept in the note " + listOfNotNull("\"Voice notes\"".takeIf { photos < card.names.size }, "\"Photos\"".takeIf { photos > 0 }).joinToString(" and ")
                    else -> "Nothing was deleted. A note uses it again, or the file has been moved."
                },
            )
        }
    }
}

@Composable
private fun Outcome(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

/** Note text, shortened until tapped, with its recordings. Text about to change is shown in full with [all]. */
@Composable
private fun Clip(text: String, color: Color = Color.Unspecified, struck: Boolean = false, all: Boolean = false) {
    var open by remember(text) { mutableStateOf(all) }
    val recordings = Recordings.names(text)
    val words = if (recordings.isEmpty()) text else Recordings.describe(text, "").trim('\n')
    val long = !all && (words.length > 400 || words.count { it == '\n' } > 7)
    if (words.isNotEmpty() || recordings.isEmpty()) {
        Text(
            words,
            color = color,
            textDecoration = if (struck) TextDecoration.LineThrough else null,
            maxLines = if (open || !long) Int.MAX_VALUE else 8,
        )
    }
    if (long) TextButton(onClick = { open = !open }, contentPadding = PaddingValues(0.dp)) {
        Text(if (open) "Show less" else "Show all")
    }
    recordings.forEach { LinkedRecording(it, color) }
}
