package dev.noteschat.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.noteschat.ChatController
import dev.noteschat.R
import dev.noteschat.VoiceState
import dev.noteschat.core.Recordings
import dev.noteschat.core.Speech
import dev.noteschat.llm.Player
import java.io.File

@Composable
internal fun Composer(ready: Boolean, loading: Boolean, busy: Boolean, controller: ChatController) {
    val context = LocalContext.current
    val voice by controller.voice.collectAsState()
    val transcript by controller.transcript.collectAsState()
    val keep by controller.keepRecording.collectAsState()
    val recording by controller.recording.collectAsState()
    val photoNote by controller.photoNote.collectAsState()
    val problem by controller.voiceProblem.collectAsState()
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) controller.listen() else controller.microphoneRefused()
    }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken) controller.openPhoto(Uri.fromFile(controller.cameraFile), fromCamera = true)
    }
    val choosePhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { controller.openPhoto(it) } }
    val draft by controller.draft.collectAsState()
    val useEarlier by controller.useEarlier.collectAsState()
    val messages by controller.messages.collectAsState()
    if (messages.isNotEmpty() && voice == VoiceState.Idle) Row(
        // The whole row is the switch, for the finger and for TalkBack.
        Modifier.fillMaxWidth().toggleable(value = !useEarlier, role = Role.Switch) { controller.useEarlierMessages(!it) }.padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("New task each time", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = !useEarlier, onCheckedChange = null, modifier = Modifier.padding(vertical = 8.dp))
    }
    InputBar(
        text = draft,
        onText = controller::write,
        ready = ready,
        loading = loading,
        busy = busy,
        voice = voice,
        transcript = transcript,
        problem = problem,
        onTranscriptTaken = controller::transcriptTaken,
        onSend = controller::send,
        onStop = controller::stop,
        onSpeak = {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) controller.listen()
            else askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
        },
        onSpeechDone = controller::finishListening,
        onSpeechCancel = controller::cancelListening,
        keep = keep,
        onKeep = controller::keepRecording,
        recording = recording,
        player = controller.player,
        onRemoveRecording = controller::removeRecording,
        onTakePhoto = {
            controller.cameraFile.parentFile?.mkdirs()
            try {
                takePhoto.launch(FileProvider.getUriForFile(context, "${context.packageName}.photos", controller.cameraFile))
            } catch (_: ActivityNotFoundException) {
                controller.noCamera()
            }
        },
        onChoosePhoto = { choosePhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        onReadPhoto = controller::readPhoto,
        photoNote = photoNote,
    )
}

/** Speech arrives here as ordinary text to edit. Only the Send button passes it on. [text] is cleared by the controller once the message is stored. */
@Composable
internal fun InputBar(
    text: String,
    onText: (String) -> Unit,
    ready: Boolean,
    busy: Boolean,
    voice: VoiceState,
    transcript: String?,
    problem: String?,
    onTranscriptTaken: () -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onSpeak: () -> Unit,
    onSpeechDone: () -> Unit,
    onSpeechCancel: () -> Unit,
    keep: Boolean,
    onKeep: (Boolean) -> Unit,
    recording: File?,
    player: Player,
    onRemoveRecording: () -> Unit,
    onTakePhoto: () -> Unit = {},
    onChoosePhoto: () -> Unit = {},
    onReadPhoto: () -> Unit = {},
    loading: Boolean = false,
    photoNote: Boolean = false,
) {
    val isPhoto = recording != null && Recordings.isPhoto(recording.name)
    var choose by remember { mutableStateOf(false) }
    // Where the text came from. It is noted when the text arrives, because the photo or recording can be removed before sending.
    var spoken by rememberSaveable { mutableStateOf(false) }
    var read by rememberSaveable { mutableStateOf(false) }
    var askRemove by rememberSaveable { mutableStateOf(false) }
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    if (askRemove && recording != null) {
        DeleteRecordingDialog(if (isPhoto) "Remove this photo?" else "Delete this recording?", "It has not been saved in a note.", if (isPhoto) "Remove photo" else "Delete recording", onClose = { askRemove = false }, onRemoveRecording)
    }
    if (askDiscard && voice is VoiceState.Listening) {
        DeleteRecordingDialog("Discard this recording?", "Recording goes on until you choose.", "Discard", onClose = { askDiscard = false }, onSpeechCancel)
    }
    LaunchedEffect(transcript) {
        if (transcript != null) {
            onText(if (text.isBlank()) transcript else "${text.trimEnd()}${if (isPhoto) "\n" else " "}$transcript")
            if (isPhoto) read = true else spoken = true
            onTranscriptTaken()
        }
    }
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp, top = 4.dp)) {
        val plain = isPhoto && photoNote
        val note = when {
            plain && problem == null -> "A photo note. Write a caption if you like, then send."
            text.isBlank() || !spoken && !read -> problem
            spoken && read -> "Written from speech and read from a photo. Check it, above all the numbers, and fix any mistakes. Then send."
            read -> "Read from a photo. Check it, above all the numbers, and fix any mistakes. Then send."
            else -> "Written from speech. Check it and fix any mistakes, then send."
        }
        if (note != null && voice == VoiceState.Idle) {
            Text(
                note,
                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                color = if (spoken || read || plain && problem == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (recording != null && voice == VoiceState.Idle) {
            Row(Modifier.padding(start = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (isPhoto) {
                    PhotoView(recording, Modifier.weight(1f, fill = false).heightIn(max = 160.dp))
                    if (text.isBlank()) TextButton(onClick = onReadPhoto, enabled = ready && !busy) { Text("Read text") }
                } else PlayButton(recording, player, modifier = Modifier.weight(1f))
                IconButton(onClick = { askRemove = true }, enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = "Remove recording")
                }
            }
        }
        when (voice) {
            is VoiceState.Listening -> Column {
                val limit = if (keep && voice.mayKeep) Recordings.MAX_SECONDS else Speech.MAX_SECONDS
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Listening  ${clock(voice.seconds)}" + if (voice.seconds >= limit - 30) " of ${clock(limit)}" else "",
                        Modifier.weight(1f).padding(start = 12.dp),
                    )
                    TextButton(onClick = { if (keep && voice.mayKeep) askDiscard = true else onSpeechCancel() }) { Text("Cancel") }
                    Button(onClick = onSpeechDone) { Text("Done") }
                }
                if (voice.mayKeep) {
                    // Too late to start keeping it once it is longer than a kept recording may be.
                    val possible = keep || voice.seconds < Recordings.MAX_SECONDS
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Keep the recording, up to ${Recordings.MAX_SECONDS} seconds", Modifier.weight(1f).padding(start = 12.dp))
                        Switch(checked = keep, onCheckedChange = onKeep, modifier = Modifier.semantics { contentDescription = "Keep the recording" }, enabled = possible)
                    }
                }
            }
            VoiceState.Writing, VoiceState.Reading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val step = if (voice == VoiceState.Reading) "Reading the photo\u2026" else "Writing down what you said\u2026"
                Text(if (loading) "Loading the model\u2026 Next: ${step.replaceFirstChar(Char::lowercase)}" else step, Modifier.weight(1f).padding(start = 12.dp))
                TextButton(onClick = onSpeechCancel) { Text("Cancel") }
            }
            VoiceState.Idle -> Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        onText(it)
                        if (it.isBlank()) {
                            spoken = false
                            read = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(if (plain) "Caption" else "Write, ask or speak") },
                    trailingIcon = {
                        Row {
                            Box {
                                IconButton(onClick = { choose = true }, enabled = recording == null && !busy) {
                                    Icon(painterResource(R.drawable.ic_photo), contentDescription = "Add a photo")
                                }
                                DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                                    DropdownMenuItem(text = { Text("Take a photo") }, onClick = { choose = false; onTakePhoto() })
                                    DropdownMenuItem(text = { Text("Choose from gallery") }, onClick = { choose = false; onChoosePhoto() })
                                }
                            }
                            IconButton(onClick = onSpeak, enabled = ready && !busy) {
                                Icon(painterResource(R.drawable.ic_mic), contentDescription = "Speak")
                            }
                        }
                    },
                    shape = RoundedCornerShape(24.dp),
                    maxLines = 8,
                )
                if (busy) {
                    FilledIconButton(onClick = onStop, modifier = Modifier.padding(bottom = 4.dp)) {
                        Icon(painterResource(R.drawable.ic_stop), contentDescription = "Stop")
                    }
                } else {
                    FilledIconButton(
                        onClick = {
                            onSend(text)
                            spoken = false
                            read = false
                        },
                        enabled = if (text.isBlank() || plain) recording != null else ready,
                        modifier = Modifier.padding(bottom = 4.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_send), contentDescription = "Send")
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteRecordingDialog(title: String, text: String, action: String, onClose: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                onClose()
                onConfirm()
            }) { Text(action, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Keep") } },
    )
}
