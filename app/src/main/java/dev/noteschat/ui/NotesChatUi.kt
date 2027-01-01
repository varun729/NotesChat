package dev.noteschat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import dev.noteschat.ChatController
import dev.noteschat.ModelState
import dev.noteschat.Phone
import dev.noteschat.core.Names
import dev.noteschat.core.WithInstructions

// An ink-and-paper palette. Tertiary (green) marks added text, error (red pencil) marks text to be removed.
private val Light = lightColorScheme(
    primary = Color(0xFF1D4B5C), onPrimary = Color.White,
    primaryContainer = Color(0xFFD5E5EA), onPrimaryContainer = Color(0xFF0C2F3B),
    secondaryContainer = Color(0xFFD5E5EA), onSecondaryContainer = Color(0xFF0C2F3B),
    background = Color(0xFFF5F7F6), onBackground = Color(0xFF17201F),
    surface = Color(0xFFF5F7F6), onSurface = Color(0xFF17201F),
    surfaceVariant = Color(0xFFE4EAE8), onSurfaceVariant = Color(0xFF4A5755),
    surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFE4EAE8), outline = Color(0xFF6E7C79),
    outlineVariant = Color(0xFFCBD4D1),
    tertiary = Color(0xFF256B43), error = Color(0xFFAD3423), onError = Color.White,
)

private val Dark = darkColorScheme(
    primary = Color(0xFF93C9DA), onPrimary = Color(0xFF07303D),
    primaryContainer = Color(0xFF1E4250), onPrimaryContainer = Color(0xFFD5E9F0),
    secondaryContainer = Color(0xFF1E4250), onSecondaryContainer = Color(0xFFD5E9F0),
    background = Color(0xFF101615), onBackground = Color(0xFFE0E6E4),
    surface = Color(0xFF101615), onSurface = Color(0xFFE0E6E4),
    surfaceVariant = Color(0xFF283230), onSurfaceVariant = Color(0xFFA9B6B3),
    surfaceContainer = Color(0xFF1A2220), surfaceContainerHigh = Color(0xFF222B29),
    surfaceContainerHighest = Color(0xFF2C3634), outline = Color(0xFF889693),
    outlineVariant = Color(0xFF394543),
    tertiary = Color(0xFF86D3A2), error = Color(0xFFFF9C8A), onError = Color(0xFF561106),
)

@Composable
internal fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

@Composable
fun NotesChatUi(controller: ChatController) {
    AppTheme {
        val context = LocalContext.current
        var showNotes by rememberSaveable { mutableStateOf(false) }
        var openNote by rememberSaveable { mutableStateOf<Long?>(null) }
        var showInstructions by rememberSaveable { mutableStateOf(false) }
        var showNames by rememberSaveable { mutableStateOf(false) }
        var showSettings by rememberSaveable { mutableStateOf(false) }
        var showTutorial by rememberSaveable { mutableStateOf(false) }
        val firstUse by controller.tutorial.collectAsState()
        val names by controller.names.collectAsState()
        val instructions by controller.instructions.collectAsState()
        val notes by controller.notes.collectAsState()
        val model by controller.model.collectAsState()
        val busy by controller.busy.collectAsState()
        val cropping by controller.cropping.collectAsState()

        BackHandler(enabled = showNotes || openNote != null) {
            if (openNote != null) openNote = null else showNotes = false
        }
        val note = openNote?.let { id -> notes.firstOrNull { it.id == id } }
        val recordings = remember(controller) { RecordingAccess(controller.player, controller::findRecording) }
        CompositionLocalProvider(LocalRecordings provides recordings) {
            val crop = cropping
            when {
                crop != null -> CropScreen(
                    crop.photo, crop.fromCamera, remember { Phone.hasPen(context) }, crop.drawn, controller::drawOnPhoto, controller::undoDrawing,
                    controller::turnPhoto, controller::usePhoto, controller::cancelCrop,
                )
                // The questions of the chat screen, such as the one about the calendar, come after it.
                showTutorial || firstUse -> TutorialScreen(onClose = {
                    showTutorial = false
                    controller.tutorialSeen()
                })
                showNames -> NamesScreen(
                    saved = names,
                    found = remember(instructions, notes) { Names.found(instructions, notes) },
                    onSave = controller::saveNames,
                    onBack = { showNames = false },
                )
                showInstructions -> InstructionsScreen(
                    saved = instructions,
                    onAdd = controller::addInstruction,
                    canReorganise = (model is ModelState.Ready || model is ModelState.Loading) && !busy,
                    onReorganise = {
                        showInstructions = false
                        showSettings = false // The answer comes in the chat.
                        controller.reorganiseInstructions()
                    },
                    onSave = controller::saveInstructions,
                    onBack = { showInstructions = false },
                )
                showSettings -> SettingsScreen(
                    controller,
                    onInstructions = { showInstructions = true },
                    onNames = { showNames = true },
                    onBack = { showSettings = false },
                )
                note != null -> NoteScreen(note, onBack = { openNote = null })
                showNotes -> NotesScreen(
                    notes = notes,
                    export = controller::exportMarkdown,
                    onOpen = { openNote = it },
                    onBack = { showNotes = false },
                )
                else -> ChatScreen(
                    controller = controller,
                    noteCount = notes.size,
                    onNotes = { showNotes = true },
                    onTutorial = { showTutorial = true },
                    onSettings = { showSettings = true },
                    onOpenNote = { id ->
                        if (id == WithInstructions.ID) showInstructions = true
                        else if (notes.any { it.id == id }) openNote = id
                    },
                )
            }
        }
    }
}
