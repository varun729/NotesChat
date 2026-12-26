package dev.noteschat

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.noteschat.core.Card
import dev.noteschat.core.Change
import dev.noteschat.core.Consolidation
import dev.noteschat.core.Speech
import dev.noteschat.core.LineRef
import dev.noteschat.data.NotesDb
import dev.noteschat.llm.Player
import dev.noteschat.ui.AppTheme
import dev.noteschat.ui.InputBar
import dev.noteschat.ui.InstructionsScreen
import dev.noteschat.ui.LocalRecordings
import dev.noteschat.ui.Messages
import dev.noteschat.ui.NoteScreen
import dev.noteschat.ui.NotesChatUi
import dev.noteschat.ui.RecordingAccess
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real screens, controller and database. Only the model is missing. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class ScreenTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<NotesChatApp>()

    private fun shot(name: String) {
        val file = File("build/shots/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    /** Fills the database as a chat would, and shows it with a new controller, as after a restart. */
    private fun chat(): NotesDb {
        val db = NotesDb(context)
        db.create("Renovation", "Paint: shade 7862\nPlumber comes Tuesday at 10")
        db.create("Shopping list", "milk\neggs\nbread")
        db.append(2, "coffee")
        db.create("Old wifi", "mango-4471")
        db.insertMessage(true, "add coffee to the shopping list")
        db.updateMessage(db.insertMessage(false, "I have added coffee to \"Shopping list\".")
            .copy(cards = listOf(Card.Added("a", 2, "Shopping list", "coffee", createdNote = false))))
        db.insertMessage(true, "The plumber moved to 11, and delete the old wifi note")
        db.updateMessage(db.insertMessage(false, "Both changes are waiting for your confirmation.").copy(cards = listOf(
            Card.Proposal("p", Change.ReplaceLine(1, "Renovation", LineRef(2, "Plumber comes Tuesday at 10"), "Plumber comes Tuesday at 11")),
            Card.Proposal("d", Change.DeleteNote(3, "Old wifi", "mango-4471")),
        )))
        val controller = ChatController(context)
        compose.setContent {
            AppTheme {
                val messages by controller.messages.collectAsState()
                Surface { Messages(messages, false, controller, {}, Modifier.fillMaxSize()) }
            }
        }
        waitFor("Delete the note Old wifi")
        return db
    }

    @Test fun `the app opens on the download screen`() {
        ActivityScenario.launch(MainActivity::class.java).use { it.onActivity { a -> assertEquals(false, a.isFinishing) } }
        val controller = ChatController(context).also { it.onForeground() }
        compose.setContent { NotesChatUi(controller) }
        waitFor("Download model")
        shot("1-setup")
    }

    @Test fun `buttons apply exactly what the cards show`() {
        val db = chat()
        assertEquals("Paint: shade 7862\nPlumber comes Tuesday at 10", db.get(1)!!.body)
        shot("2-waiting")
        compose.onNodeWithText("Change").performClick()
        waitFor("Changed")
        compose.onNodeWithText("Delete").performClick()
        waitFor("Deleted")
        compose.onNodeWithText("Undo").performClick()
        waitFor("Taken back")
        assertEquals("Paint: shade 7862\nPlumber comes Tuesday at 11", db.get(1)!!.body)
        assertEquals("milk\neggs\nbread", db.get(2)!!.body)
        assertNull(db.get(3))
        shot("3-done")
    }

    @Test fun `renaming a note offers to update the instruction that names it`() {
        val db = NotesDb(context)
        db.create("Todo tasks", "call bank")
        db.updateMessage(db.insertMessage(false, "The new title is waiting for your confirmation.")
            .copy(cards = listOf(Card.Proposal("r", Change.RenameNote(1, "Todo tasks", "Work list")))))
        val controller = ChatController(context)
        controller.saveInstructions("Put all todo tasks in the note Todo tasks\nAnswer briefly")
        compose.setContent {
            AppTheme {
                val messages by controller.messages.collectAsState()
                Surface { Messages(messages, false, controller, {}, Modifier.fillMaxSize()) }
            }
        }
        waitFor("Rename note")
        compose.onNodeWithText("Change").performClick()
        waitFor("Change an instruction")
        assertEquals("Work list", db.get(1)!!.title)
        assertEquals("Put all todo tasks in the note Todo tasks\nAnswer briefly", controller.instructions.value)
        shot("8-rename")
        compose.onNodeWithText("Change").performClick()
        compose.waitUntil(10_000) { controller.instructions.value.contains("Work list") }
        assertEquals("Put all todo tasks in the note Work list\nAnswer briefly", controller.instructions.value)
    }

    @Test fun `cancel changes nothing`() {
        val db = chat()
        compose.onAllNodesWithText("Cancel")[0].performClick()
        waitFor("Nothing was changed")
        compose.onAllNodesWithText("Cancel")[0].performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Cancel").fetchSemanticsNodes().isEmpty() }
        assertEquals("Paint: shade 7862\nPlumber comes Tuesday at 10", db.get(1)!!.body)
        assertEquals("mango-4471", db.get(3)!!.body)
    }

    @Test fun `speech is only sent after the user checks it`() {
        val sent = mutableListOf<String>()
        var voice by mutableStateOf<VoiceState>(VoiceState.Listening(12))
        var transcript by mutableStateOf<String?>(null)
        var recording by mutableStateOf<File?>(null)
        compose.setContent {
            AppTheme {
                Surface {
                    InputBar(true, voice != VoiceState.Idle, voice, transcript, null, { transcript = null }, { sent += it }, {}, {}, {}, {}, true, {}, recording, Player(), { recording = null })
                }
            }
        }
        waitFor("Listening  0:12 of 0:30")
        shot("5-listening")
        voice = VoiceState.Idle
        recording = sound(12)
        transcript = "kal shaam 5 baje dentist, purani X-ray le jaani hai"
        waitFor("Check it and fix any mistakes")
        compose.waitForIdle()
        shot("6-check")
        assertEquals(emptyList<String>(), sent)
        compose.onNodeWithText("kal shaam", substring = true).performTextReplacement("kal shaam 6 baje dentist")
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf("kal shaam 6 baje dentist"), sent)
        compose.onNodeWithText("Check it and fix any mistakes", substring = true).assertDoesNotExist()
    }

    private fun sound(seconds: Int, folder: File = context.cacheDir) = File(folder, "Voice 2026-12-25 200612.wav").apply {
        parentFile!!.mkdirs()
        writeBytes(Speech.wav(ShortArray(seconds * Speech.RATE), 0 until seconds * Speech.RATE))
    }

    @Test fun `a recording is deleted only after the user says so`() {
        val unsent = sound(12, File(context.filesDir, "unsent"))
        val controller = ChatController(context) // Finds the recording again, as after a restart.
        assertEquals(unsent, controller.recording.value)
        val kept = File(context.filesDir, "recordings/${unsent.name}")
        controller.send("")
        compose.setContent { NotesChatUi(controller) }
        compose.waitUntil(10_000) { controller.notes.value.any { it.title == "Voice notes" } && !controller.busy.value }
        assertEquals(true, kept.isFile)
        assertNull(controller.recording.value)
        val card = controller.messages.value.last().cards.single() as Card.Added
        controller.undo(controller.messages.value.last().id, card.id)
        waitFor("Delete the recording too?")
        assertEquals(emptyList<Any>(), NotesDb(context).all())
        assertEquals(true, kept.isFile)
        shot("10-ask")
        controller.send("yes")
        waitFor("Please use the buttons")
        assertEquals(true, kept.isFile)
        // The question is still there after a restart.
        assertEquals(true, NotesDb(context).messages(9).any { m -> m.cards.any { it is Card.Recording && it.names == listOf(kept.name) } })
        compose.onNodeWithText("Delete recording").performClick()
        compose.waitUntil(10_000) { !kept.exists() }
        waitFor("Deleted")
    }

    @Test fun `a recording without an answer is kept when the chat is cleared`() {
        val unsent = sound(3, File(context.filesDir, "unsent"))
        val kept = File(context.filesDir, "recordings/${unsent.name}")
        val controller = ChatController(context)
        controller.send("")
        compose.waitUntil(10_000) { controller.notes.value.isNotEmpty() && !controller.busy.value }
        val message = controller.messages.value.last()
        controller.undo(message.id, message.cards.single().id)
        compose.waitUntil(10_000) { controller.messages.value.last().cards.size == 2 }
        controller.clearChat()
        compose.waitUntil(10_000) { controller.messages.value.isEmpty() && !controller.busy.value }
        assertEquals("![[${kept.name}]]", NotesDb(context).all().single().body)
        assertEquals(true, kept.isFile)
    }

    @Test fun `removing or cancelling a recording asks first`() {
        val file = sound(4)
        var voice by mutableStateOf<VoiceState>(VoiceState.Idle)
        var removed = 0
        var cancelled = 0
        compose.setContent {
            AppTheme {
                InputBar(true, voice != VoiceState.Idle, voice, null, null, {}, {}, {}, {}, {}, { cancelled++ }, true, {}, file, Player(), { removed++ })
            }
        }
        compose.onNodeWithContentDescription("Remove recording").performClick()
        waitFor("Delete this recording?")
        compose.onNodeWithText("Keep").performClick()
        assertEquals(0, removed)
        compose.onNodeWithContentDescription("Remove recording").performClick()
        compose.onNodeWithText("Delete recording").performClick()
        assertEquals(1, removed)
        voice = VoiceState.Listening(5)
        compose.onNodeWithText("Cancel").performClick()
        waitFor("Discard this recording?")
        assertEquals(0, cancelled)
        compose.onNodeWithText("Discard").performClick()
        assertEquals(1, cancelled)
    }

    @Test fun `deleting a note keeps its recording until that is confirmed too`() {
        val kept = sound(4, File(context.filesDir, "recordings"))
        val body = "Monday\n![[${kept.name}]]"
        val db = NotesDb(context)
        val note = db.create("Gym", body)
        val question = db.insertMessage(false, "Delete it?")
        db.updateMessage(question.copy(cards = listOf(Card.Proposal("p", Change.DeleteNote(note.id, "Gym", body)))))
        val controller = ChatController(context)
        compose.waitUntil(10_000) { controller.messages.value.isNotEmpty() }
        controller.confirm(question.id, "p")
        compose.waitUntil(10_000) { controller.messages.value.single().cards.size == 2 }
        assertEquals(emptyList<Any>(), NotesDb(context).all())
        assertEquals(true, kept.isFile)
        controller.answerRecording(question.id, controller.messages.value.single().cards.last().id, delete = false)
        compose.waitUntil(10_000) { controller.notes.value.any { it.title == "Voice notes" } }
        assertEquals("![[${kept.name}]]", NotesDb(context).all().single().body)
        assertEquals(true, kept.isFile)
    }

    @Test fun `answering another question leaves a waiting recording alone`() {
        val db = NotesDb(context)
        val note = db.create("Gym", "Monday")
        val question = db.insertMessage(false, "Delete it?")
        db.updateMessage(question.copy(cards = listOf(Card.Proposal("p", Change.DeleteNote(note.id, "Gym", "Monday")))))
        val unsent = sound(4, File(context.filesDir, "unsent"))
        val controller = ChatController(context)
        controller.send("yes")
        compose.waitUntil(10_000) { controller.messages.value.size == 3 && !controller.busy.value }
        assertEquals(emptyList<Any>(), NotesDb(context).all())
        assertEquals(true, unsent.isFile)
        assertEquals(unsent, controller.recording.value)
    }

    @Test fun `a recording is not lost when the model can't file it`() {
        sound(5, File(context.filesDir, "unsent"))
        val controller = ChatController(context)
        controller.send("call the plumber")
        compose.waitUntil(10_000) { controller.notes.value.isNotEmpty() && !controller.busy.value }
        val body = NotesDb(context).all().single().body
        assertEquals(true, body.contains(": call the plumber\n![[Voice 2026-12-25 200612.wav]]"))
        compose.setContent {
            CompositionLocalProvider(LocalRecordings provides RecordingAccess(controller.player, controller::findRecording)) {
                AppTheme { NoteScreen(controller.notes.value.single(), {}) }
            }
        }
        waitFor("Recording  0:05")
        shot("9-note")
    }

    @Test fun `a rewritten set of rules shows what may be missing, and waits`() {
        val db = NotesDb(context)
        val old = "Put todo tasks in the note Todo tasks\nAnswer in Hinglish\nNever use emojis"
        val new = "Put all todo tasks in the note Todo tasks, and answer in Hinglish."
        val message = db.insertMessage(false, "Here is a new wording.")
        db.updateMessage(message.copy(cards = listOf(Card.Proposal("p", Change.RewriteInstructions(old, new)))))
        val controller = ChatController(context)
        controller.saveInstructions(old)
        compose.setContent { NotesChatUi(controller) }
        waitFor("This may be missing")
        compose.onNodeWithText("Never use emojis").assertExists()
        shot("12-rewrite")
        assertEquals(old, controller.instructions.value)
        controller.confirm(message.id, "p")
        compose.waitUntil(10_000) { controller.instructions.value == new }
    }

    @Test fun `duplicate and similar cards survive a restart and do only what is tapped`() {
        val db = NotesDb(context)
        val shopping = db.create("Shopping list", "milk\neggs")
        val dentist = db.create("Dentist", "Friday 1 January at 4 pm")
        val new = db.create("Dentist visit", "Dentist is on 1 January at 5 pm")
        val message = db.insertMessage(false, "Saved.")
        db.updateMessage(message.copy(cards = listOf(
            Card.Duplicate("d", shopping.id, "Shopping list", "milk"),
            Card.Similar("s", dentist.id, "Dentist", LineRef(1, "Friday 1 January at 4 pm"), new.id, "Dentist is on 1 January at 5 pm"),
        )))
        val controller = ChatController(context)
        compose.setContent { NotesChatUi(controller) }
        waitFor("Similar to a line in Dentist")
        shot("13-similar")
        controller.send("yes")
        waitFor("Please use the buttons above")
        assertEquals(3, NotesDb(context).all().size)
        compose.onNodeWithText("Replace").performClick()
        waitFor("Replaced")
        compose.onNodeWithText("Add it again").performClick()
        waitFor("Added again")
        val notes = NotesDb(context).all().associate { it.title to it.body }
        assertEquals(mapOf("Shopping list" to "milk\neggs\nmilk", "Dentist" to "Dentist is on 1 January at 5 pm"), notes)
    }

    @Test fun `a plan changes nothing until it is confirmed, joins only what is chosen, and can be undone`() {
        val db = NotesDb(context)
        val dentist = db.create("Dentist", "Friday 4 pm")
        val tooth = db.create("Tooth", "Ask about fees")
        val car = db.create("Car", "Tyres 33 psi")
        val service = db.create("Car service", "12 January")
        val groups = listOf(Consolidation.Group(dentist, listOf(tooth)), Consolidation.Group(car, listOf(service)))
        val message = db.insertMessage(false, Consolidation.summary(12, groups, vault = true))
        db.updateMessage(message.copy(cards = listOf(Card.Plan("p", groups.map(Consolidation::planned)))))
        fun state() = NotesDb(context).all().associate { it.title to it.body }
        val start = state()
        val controller = ChatController(context)
        compose.setContent { NotesChatUi(controller) }
        waitFor("Join all")
        shot("15-plan")
        controller.send("yes")
        waitFor("Please use the buttons under the plan")
        assertEquals(start, state())
        controller.choosePlanGroup(message.id, "p", 1, false)
        waitFor("Join 1 of 2")
        compose.onNodeWithText("Join 1 of 2").performClick()
        waitFor("Joined 2 notes into 1.")
        assertEquals(mapOf("Dentist" to "Friday 4 pm\n\n## Tooth\n\nAsk about fees", "Car" to "Tyres 33 psi", "Car service" to "12 January"), state())
        compose.onNodeWithText("Undo").performClick()
        waitFor("Undone. All notes are as they were.")
        assertEquals(start, state())
    }

    @Test fun `names are saved in the app`() {
        val controller = ChatController(context)
        controller.saveInstructions("Homework of Ishaan goes in School")
        compose.setContent { NotesChatUi(controller) }
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Names for speech").performClick()
        compose.onNodeWithText("Family, friends, places").performTextReplacement("Kavya\nAyush")
        shot("14-names")
        compose.onNodeWithText("Save").performClick()
        assertEquals("Kavya\nAyush", ChatController(context).names.value)
    }

    /** The file and key names were set in version 0.2. Renaming them would lose the instructions in an update. */
    @Test fun `instructions survive an update and never go to the vault`() {
        val vault = File(context.cacheDir, "vault").apply { File(this, ".obsidian").mkdirs() }
        context.getSharedPreferences("instructions", Context.MODE_PRIVATE).edit().putString("text", "Answer in Hinglish").commit()
        val controller = ChatController(context)
        assertEquals("Answer in Hinglish", controller.instructions.value)
        controller.useVault(vault.path)
        compose.waitUntil(10_000) { controller.vault.value == vault.path && !controller.busy.value }
        controller.saveInstructions("Answer in English")
        assertEquals("Answer in English", ChatController(context).instructions.value)
        controller.useVault(null)
        compose.waitUntil(10_000) { controller.vault.value == null && !controller.busy.value }
        assertEquals("Answer in English", controller.instructions.value)
        assertEquals(emptyList<File>(), vault.walkTopDown().filter { it.isFile }.toList())
    }

    @Test fun `instructions are edited and saved`() {
        val controller = ChatController(context)
        controller.saveInstructions("Put all todo tasks in the note Todo tasks\n\n Answer in Hinglish ")
        assertEquals("Put all todo tasks in the note Todo tasks\nAnswer in Hinglish", controller.instructions.value)
        var closed = false
        compose.setContent { AppTheme { InstructionsScreen(controller.instructions.collectAsState().value, controller::addInstruction, true, { closed = true }, controller::saveInstructions, {}) } }
        shot("11-rules")
        compose.onNodeWithText("Add a rule").performTextReplacement("Never use emojis")
        compose.onNodeWithText("Add rule").performClick()
        assertEquals("Put all todo tasks in the note Todo tasks\nAnswer in Hinglish\nNever use emojis", controller.instructions.value)
        compose.onNodeWithText("Edit all").performClick()
        waitFor("of 1200 characters")
        shot("7-instructions")
        compose.onNodeWithText("Answer in Hinglish", substring = true).performTextReplacement("Answer in English")
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor("Leave without saving?")
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithText("Save").performClick()
        waitFor("Add rule")
        assertEquals(false, closed)
        compose.onNodeWithText("Reorganise into a paragraph").performClick()
        assertEquals(true, closed)
        assertEquals("Answer in English", ChatController(context).instructions.value)
    }

    @Test @Config(qualifiers = "w412dp-h915dp-night-xhdpi") fun `dark theme`() {
        chat()
        shot("4-dark")
    }
}
