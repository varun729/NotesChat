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
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.noteschat.core.PenStroke
import dev.noteschat.core.Recordings
import dev.noteschat.core.Card
import dev.noteschat.core.Change
import dev.noteschat.core.Consolidation
import dev.noteschat.core.Speech
import dev.noteschat.core.LineRef
import dev.noteschat.core.Meaning
import dev.noteschat.core.VaultNotes
import dev.noteschat.data.NotesDb
import dev.noteschat.llm.LocalModel
import dev.noteschat.llm.Player
import dev.noteschat.ui.AppTheme
import dev.noteschat.ui.CalendarDialog
import dev.noteschat.ui.InputBar
import dev.noteschat.ui.InstructionsScreen
import dev.noteschat.ui.LocalRecordings
import dev.noteschat.ui.Messages
import dev.noteschat.ui.NoteScreen
import dev.noteschat.ui.NotesChatUi
import dev.noteschat.ui.RecordingAccess
import java.io.File
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.noteschat.core.ProposalStatus
import dev.noteschat.data.canUndo
import dev.noteschat.ui.CropScreen
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performTouchInput
import org.robolectric.shadows.ShadowEnvironment

/** The real screens, controller and database. Only the model is missing. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class ScreenTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<NotesChatApp>()

    private val vault = File(context.cacheDir, "vault")
    private val recordings = File(vault, "Recordings")

    @Before fun chooseVault() {
        File(vault, ".obsidian").mkdirs()
        choose(vault.path)
        // The app itself has started before this, without any settings, which is a first use.
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().putBoolean("tutorial_open", false).commit()
    }

    private fun choose(path: String?) = context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().putString("vault", path).commit()

    /** The vault as the app sees it, with the same note numbers. */
    private fun notes() = VaultNotes(vault, NotesDb(context))

    /** Without the lines that say when joined notes were created, after checking that they are there. */
    private fun timeless(text: String): String {
        assertEquals("## " in text, "Created " in text)
        return text.replace(Regex("Created \\d+ \\w+ \\d{4}, \\d+:\\d\\d [ap]m\n\n"), "")
    }

    private fun shot(name: String) {
        val file = File("build/shots/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    /** Fills the database as a chat would, and shows it with a new controller, as after a restart. */
    private fun chat(): VaultNotes {
        val db = NotesDb(context)
        val notes = notes()
        notes.create("Renovation", "Paint: shade 7862\nPlumber comes Tuesday at 10")
        notes.create("Shopping list", "milk\neggs\nbread")
        notes.append(2, "coffee")
        notes.create("Old wifi", "mango-4471")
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
        return notes
    }

    @Test fun `the app opens on the download screen`() {
        choose(null)
        ActivityScenario.launch(MainActivity::class.java).use { it.onActivity { a -> assertEquals(false, a.isFinishing) } }
        val controller = ChatController(context).also { it.onForeground() }
        compose.setContent { NotesChatUi(controller) }
        waitFor("Download model")
        shot("1-setup")
    }

    @Test fun `the calendar is set up step by step`() {
        val provider = org.robolectric.Robolectric.buildContentProvider(FakeCalendarProvider::class.java).create("com.android.calendar").get()
        val controller = ChatController(context)
        compose.setContent { AppTheme { CalendarDialog(controller) {} } }
        waitFor("switch it on in the list of calendars")
        shot("18-calendar")
        controller.useCalendar(true)
        compose.waitUntil(10_000) { controller.calendar.value == CalendarState.NotAllowed }
        org.robolectric.Shadows.shadowOf(context as android.app.Application).grantPermissions(*dev.noteschat.data.PhoneCalendar.PERMISSIONS.toTypedArray())
        controller.checkCalendar()
        waitFor("is not open on this phone yet")
        shot("19-missing")
        provider.calendar(5, "Notes Chat", "me@example.com", "com.google")
        compose.onNodeWithText("Look again").performScrollTo().performClick()
        waitFor("Connected to Notes Chat in me@example.com")
        controller.useCalendar(false)
        waitFor("switch it on in the list of calendars")
    }

    @Test fun `an entry waits until the calendar is open, and then a message makes it`() {
        val provider = org.robolectric.Robolectric.buildContentProvider(FakeCalendarProvider::class.java).create("com.android.calendar").get()
        provider.calendar(5, "Notes Chat", "me@example.com", "com.google", visible = 0)
        org.robolectric.Shadows.shadowOf(context as android.app.Application).grantPermissions(*dev.noteschat.data.PhoneCalendar.PERMISSIONS.toTypedArray())
        val phone = dev.noteschat.data.PhoneCalendar(context)
        val at = java.time.LocalDate.now().plusDays(3).atTime(16, 0)
        val wanted = dev.noteschat.core.Entry(0, "Dentist", at, at.plusHours(1), alertMinutes = 30)
        assertNull(phone.add(wanted)) // It is switched off.
        val db = NotesDb(context)
        val note = notes().create("Reminders", "Dentist at 4")
        val waiting = Card.Unscheduled("w", wanted, note.id, note.title, "Dentist at 4", "Dentist at 4")
        assertEquals(waiting, dev.noteschat.data.CardJson.decode(dev.noteschat.data.CardJson.encode(listOf(waiting))).single())
        db.updateMessage(db.insertMessage(false, dev.noteschat.core.Agent.NOT_OPEN).copy(cards = listOf(Card.Added("a", note.id, note.title, "Dentist at 4", createdNote = true), waiting)))
        val controller = ChatController(context)
        controller.useCalendar(true)
        controller.pretend(ModelState.Failed("no model in a test"))
        compose.setContent { AppTheme {
            val messages by controller.messages.collectAsState()
            Messages(messages, false, controller, {}, Modifier.fillMaxSize())
        } }
        waitFor("Not in your calendar yet")
        waitFor("First open the calendar")
        shot("37-waiting")
        compose.onNodeWithText("Open calendar app").performClick()
        val opened = org.robolectric.Shadows.shadowOf(context as android.app.Application).nextStartedActivity
        assertTrue("${opened.data}", "${opened.data}".startsWith("content://com.android.calendar/time/") && opened.`package` == null)
        controller.send("add it to my calendar now")
        waitFor("is still not open in your calendar app")
        compose.waitUntil(10_000) { !controller.busy.value && controller.askCalendar.value }
        assertEquals("Dentist at 4", notes().all().single().body)
        // The user switches it on, and asks again.
        provider.db.execSQL("UPDATE calendars SET visible = 1")
        controller.send("create the calendar entry that failed earlier")
        waitFor("Added to your calendar: Dentist")
        compose.waitUntil(10_000) { !controller.busy.value }
        val entry = phone.between(at, at.plusMinutes(1)).single()
        assertTrue(dev.noteschat.core.EventLine.hasEntry(notes().all().single().body))
        waitFor("New note: Reminders, and in your calendar")
        // One Undo takes back both.
        val first = controller.messages.value.first()
        assertEquals(1, first.cards.size)
        controller.undo(first.id, "a")
        compose.waitUntil(10_000) { notes().all().isEmpty() && phone.get(entry.id) == null }
    }

    @Test fun `the tutorial opens on first use, and later from the menu`() {
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().clear().commit()
        val controller = ChatController(context)
        controller.pretend(ModelState.Failed("no model in a test"))
        controller.onForeground()
        compose.waitUntil(10_000) { controller.askCalendar.value }
        compose.setContent { NotesChatUi(controller) }
        for ((i, page) in dev.noteschat.ui.TUTORIAL.withIndex()) {
            compose.onNodeWithContentDescription("Page ${i + 1} of ${dev.noteschat.ui.TUTORIAL.size}").assertExists()
            compose.onNodeWithText(page.title).assertExists()
            assertEquals(0, compose.onAllNodesWithText("Calendar and reminders").fetchSemanticsNodes().size) // That question waits.
            shot("4${i}-tutorial")
            assertEquals(true, ChatController(context).tutorial.value) // Closing the app half way shows it again.
            compose.onNodeWithText(if (page === dev.noteschat.ui.TUTORIAL.last()) "Start" else "Next").performClick()
            compose.waitForIdle()
        }
        waitFor("Calendar and reminders")
        assertEquals(false, ChatController(context).tutorial.value)
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Tutorial").performClick()
        waitFor("How to use Notes Chat")
        compose.onNodeWithText("Skip").performClick()
        compose.onNodeWithContentDescription("More").assertExists()
    }

    @Test fun `someone who has used the app before is not sent to the tutorial`() {
        // An update from a version without the tutorial. The vault was chosen before.
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().remove("tutorial_open").commit()
        assertEquals(false, ChatController(context).tutorial.value)
    }

    @Test fun `the first use asks for the calendar once`() {
        val provider = org.robolectric.Robolectric.buildContentProvider(FakeCalendarProvider::class.java).create("com.android.calendar").get()
        val controller = ChatController(context)
        controller.pretend(ModelState.Failed("no model in a test"))
        controller.onForeground()
        compose.waitUntil(10_000) { controller.askCalendar.value }
        controller.calendarAsked()
        ChatController(context).let { again ->
            again.onForeground()
            Thread.sleep(500)
            assertEquals(false, again.askCalendar.value)
        }
        // Someone who has connected it already is not asked.
        context.getSharedPreferences("notes", android.content.Context.MODE_PRIVATE).edit().remove("calendar_asked").putBoolean("calendar", true).commit()
        provider.calendar(5, "Notes Chat", "me@example.com", "com.google")
        org.robolectric.Shadows.shadowOf(context as android.app.Application).grantPermissions(*dev.noteschat.data.PhoneCalendar.PERMISSIONS.toTypedArray())
        ChatController(context).let { connected ->
            connected.onForeground()
            compose.waitUntil(10_000) { connected.calendar.value.open }
            Thread.sleep(300)
            assertEquals(false, connected.askCalendar.value)
        }
    }

    @Test fun `cards show the calendar entry, and undo and delete reach the calendar`() {
        val provider = org.robolectric.Robolectric.buildContentProvider(FakeCalendarProvider::class.java).create("com.android.calendar").get()
        provider.calendar(5, "Notes Chat", "me@example.com", "com.google")
        org.robolectric.Shadows.shadowOf(context as android.app.Application).grantPermissions(*dev.noteschat.data.PhoneCalendar.PERMISSIONS.toTypedArray())
        val phone = dev.noteschat.data.PhoneCalendar(context)
        val at = java.time.LocalDate.now().plusDays(3).atTime(16, 0)
        fun entry(title: String) = phone.add(dev.noteschat.core.Entry(0, title, at, at.plusHours(1), alertMinutes = 30))!!
        val dentist = entry("Dentist")
        val bank = entry("Bank")
        val db = NotesDb(context)
        val line = dev.noteschat.core.EventLine.of("Dentist at 4", dentist)
        val note = notes().create("Dentist", line)
        db.updateMessage(db.insertMessage(false, "Saved.").copy(cards = listOf(
            Card.Added("a", note.id, note.title, line, createdNote = true, entry = dentist),
            Card.Proposal("b", Change.EventOnly(bank.id, bank.title), calendar = listOf(dev.noteschat.core.EntryChange(bank, null))),
        )))
        val controller = ChatController(context).also { it.onForeground() }
        compose.setContent { AppTheme {
            val messages by controller.messages.collectAsState()
            Messages(messages, false, controller, {}, Modifier.fillMaxSize())
        } }
        waitFor("New note: Dentist, and in your calendar")
        waitFor("Alert 30 minutes before")
        shot("20-event")
        compose.onAllNodesWithText("Open in calendar")[0].performClick()
        val opened = org.robolectric.Shadows.shadowOf(context as android.app.Application).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW to dev.noteschat.data.PhoneCalendar.uri(dentist.id), opened.action to opened.data)
        assertNull(opened.`package`) // The default app, not one of a brand.
        compose.onNodeWithText("Undo").performClick()
        waitFor("Taken back from Dentist")
        assertNull(phone.get(dentist.id))
        assertEquals(0, notes().all().size)
        compose.onNodeWithText("Delete").performClick()
        waitFor("Deleted")
        assertNull(phone.get(bank.id))
    }

    @Test fun `a change in the calendar app is suggested once when the app opens`() {
        val provider = org.robolectric.Robolectric.buildContentProvider(FakeCalendarProvider::class.java).create("com.android.calendar").get()
        provider.calendar(5, "Notes Chat", "me@example.com", "com.google")
        org.robolectric.Shadows.shadowOf(context as android.app.Application).grantPermissions(*dev.noteschat.data.PhoneCalendar.PERMISSIONS.toTypedArray())
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().putBoolean("calendar", true).commit()
        val phone = dev.noteschat.data.PhoneCalendar(context)
        val at = java.time.LocalDate.now().plusDays(3).atTime(16, 0)
        val entry = phone.add(dev.noteschat.core.Entry(0, "Dentist", at, at.plusHours(1), alertMinutes = 30))!!
        val line = dev.noteschat.core.EventLine.of("Dentist", entry)
        val note = notes().create("Dentist", line)
        NotesDb(context).links.put(dev.noteschat.core.EventLink(entry.id, note.id, line, "Dentist", at))
        val moved = entry.copy(start = at.plusDays(1), end = at.plusDays(1).plusHours(1))
        assertTrue(phone.change(entry, moved))
        val controller = ChatController(context)
        compose.setContent { AppTheme {
            val messages by controller.messages.collectAsState()
            Messages(messages, false, controller, {}, Modifier.fillMaxSize())
        } }
        controller.onForeground()
        waitFor("Your calendar has changed")
        waitFor("The calendar has another time for this")
        shot("21-moved")
        controller.onForeground()
        Thread.sleep(1500)
        assertEquals(1, controller.messages.value.size)
        val card = controller.messages.value.single()
        controller.confirm(card.id, card.cards.single().id)
        compose.waitUntil(10_000) { notes().get(note.id)!!.body == dev.noteschat.core.EventLine.of("Dentist", moved) }
        assertEquals(moved.start, phone.get(entry.id)!!.start)
    }

    @Test fun `an alarm is sent to the clock once, and only after a tap`() {
        val db = NotesDb(context)
        val at = java.time.LocalDateTime.now().plusHours(8).withSecond(0).withNano(0)
        val once = Card.Alarm("a", at, emptyList(), "Flight")
        val weekly = Card.Alarm("b", at, listOf(java.time.DayOfWeek.SUNDAY, java.time.DayOfWeek.MONDAY), "")
        val old = Card.Alarm("c", at.minusDays(2), emptyList(), "")
        assertEquals(listOf(once, weekly, old), dev.noteschat.data.CardJson.decode(dev.noteschat.data.CardJson.encode(listOf(once, weekly, old))))
        val message = db.insertMessage(false, "Shall I set this alarm?").copy(cards = listOf(once))
        db.updateMessage(message)
        val controller = ChatController(context).also { it.onForeground() }
        compose.setContent { AppTheme {
            val messages by controller.messages.collectAsState()
            Messages(messages, false, controller, {}, Modifier.fillMaxSize())
        } }
        waitFor("Set alarm")
        shot("23-alarm")
        val shadow = org.robolectric.Shadows.shadowOf(context as android.app.Application)
        assertNull(shadow.peekNextStartedActivity())
        compose.onNodeWithText("Set alarm").performClick()
        waitFor("Sent to the Clock app")
        controller.answerAlarm(message.id, "a", set = true)
        Thread.sleep(500)
        val intent = shadow.nextStartedActivity
        assertEquals("android.intent.action.SET_ALARM", intent.action)
        assertEquals(at.hour to at.minute, intent.getIntExtra("android.intent.extra.alarm.HOUR", -1) to intent.getIntExtra("android.intent.extra.alarm.MINUTES", -1))
        assertEquals("Flight", intent.getStringExtra("android.intent.extra.alarm.MESSAGE"))
        assertNull(shadow.nextStartedActivity)
        val two = db.insertMessage(false, "x").copy(cards = listOf(weekly, old))
        db.updateMessage(two)
        val again = ChatController(context).also { it.onForeground() }
        compose.waitUntil(10_000) { again.messages.value.any { it.id == two.id } }
        again.answerAlarm(two.id, "c", set = true) // Its time has passed.
        again.answerAlarm(two.id, "b", set = true)
        compose.waitUntil(10_000) { again.messages.value.last().cards.filterIsInstance<Card.Alarm>().map { it.status } == listOf(dev.noteschat.core.ProposalStatus.APPLIED, dev.noteschat.core.ProposalStatus.OUTDATED) }
        compose.waitUntil(10_000) { shadow.peekNextStartedActivity() != null } // The card changes just before it is sent.
        assertEquals(listOf(1, 2), shadow.nextStartedActivity.getIntegerArrayListExtra("android.intent.extra.alarm.DAYS"))
        assertNull(shadow.nextStartedActivity)
    }

    @Test fun `the YouTube test shows what Google asks for`() {
        compose.setContent { AppTheme { dev.noteschat.ui.YouTubeDialog {} } }
        waitFor("dev.noteschat")
        waitFor("It can only read")
        shot("24-youtube")
    }

    @Test fun `logs can be saved and deleted`() {
        val controller = ChatController(context)
        compose.setContent { AppTheme { dev.noteschat.ui.LogsDialog(controller) {} } }
        waitFor("Now:")
        shot("22-logs")
        compose.onNodeWithText("Delete logs").performScrollTo().performClick()
        waitFor("Deleted.")
    }

    @Test fun `another model can be chosen, and Gemma comes back`() {
        val controller = ChatController(context).also { it.onForeground() }
        compose.setContent { NotesChatUi(controller) }
        waitFor("Download model")
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Model: Gemma 4 E4B").performClick()
        waitFor("By NVIDIA, experimental")
        compose.onNodeWithText("Nemotron 3.5 Bolt E4B").performClick()
        waitFor("It is a one-time 4.4 GB download")
        assertEquals(LocalModel.BOLT, ChatController(context).which.value)
        shot("17-bolt")
        compose.onNodeWithText("Use Gemma 4 E4B instead").performScrollTo().performClick()
        waitFor("It is a one-time 3.7 GB download")
        assertEquals(LocalModel.GEMMA, ChatController(context).which.value)
    }

    @Test fun `after a crash with the other model, the app starts with Gemma`() {
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().putString("model", "BOLT").putBoolean("trying", true).commit()
        val controller = ChatController(context)
        assertEquals(LocalModel.GEMMA, controller.which.value)
        assertEquals(true, controller.modelNotice.value!!.contains("back to Gemma"))
        assertEquals(LocalModel.GEMMA, ChatController(context).which.value)
        assertNull(ChatController(context).modelNotice.value)
    }

    @Test fun `undo is gone after three hours`() {
        val hour = 60 * 60 * 1000L
        val at = System.currentTimeMillis() - 5 * hour
        val added = Card.Added("a", 1, "Home", "milk", createdNote = false)
        val message = dev.noteschat.data.ChatMessage(1, false, "Saved.", listOf(added), at)
        assertEquals(listOf(true, false), listOf(at + 3 * hour - 1, at + 3 * hour).map { message.canUndo(added, it) })
        // A plan can be confirmed long after it was made, and the time runs from there.
        val before = listOf(Consolidation.Before(1, "x", 0, emptyMap()))
        val plan = Card.Plan("p", emptyList(), ProposalStatus.APPLIED, before = before, doneAt = at + 4 * hour)
        assertEquals(plan, dev.noteschat.data.CardJson.decode(dev.noteschat.data.CardJson.encode(listOf(plan))).single())
        assertEquals(listOf(true, false), listOf(at + 6 * hour, at + 7 * hour).map { message.canUndo(plan, it) })
        assertEquals(false, message.canUndo(plan.copy(doneAt = 0)))

        // On the screen, and for a tap that comes too late.
        val note = notes().create("Home", "milk")
        val db = NotesDb(context)
        db.insertMessage(false, "Saved.").let { db.updateMessage(it.copy(cards = listOf(added.copy(noteId = note.id)))) }
        ChatController(context).let { controller ->
            compose.setContent { AppTheme { Messages(controller.messages.collectAsState().value, false, controller, {}, Modifier.fillMaxSize()) } }
            waitFor("Added to Home")
            compose.onNodeWithText("Undo").assertExists()
        }
        db.writableDatabase.execSQL("UPDATE messages SET created_at = $at")
        val late = ChatController(context)
        compose.waitUntil(10_000) { late.messages.value.isNotEmpty() }
        late.undo(late.messages.value.single().id, "a")
        Thread.sleep(500)
        assertEquals("milk", notes().all().single().body)
        assertEquals(false, (late.messages.value.single().cards.single() as Card.Added).undone)
    }

    @Test fun `an old addition shows no undo`() {
        val added = Card.Added("a", 1, "Home", "milk", createdNote = false)
        val old = dev.noteschat.data.ChatMessage(1, false, "Saved.", listOf(added), System.currentTimeMillis() - 4 * 60 * 60 * 1000L)
        val controller = ChatController(context)
        compose.setContent { AppTheme { Messages(listOf(old), false, controller, {}, Modifier.fillMaxSize()) } }
        waitFor("Added to Home")
        compose.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test fun `without a vault, joining notes and undoing it work in the app`() {
        val db = NotesDb(context)
        val dentist = db.create("Dentist", "Friday 4 pm")
        val tooth = db.create("Tooth", "Ask about fees")
        val planned = Consolidation.planned(Consolidation.Group(dentist, listOf(tooth)))
        val before = Consolidation.apply(planned, db)!!
        assertEquals(mapOf("Dentist" to "Friday 4 pm\n\n## Tooth\n\nAsk about fees"), db.all().associate { it.title to timeless(it.body) })
        assertEquals(true, Consolidation.undo(before, db))
        assertEquals(mapOf("Dentist" to "Friday 4 pm", "Tooth" to "Ask about fees"), db.all().associate { it.title to timeless(it.body) })
        assertEquals(false, db.inTrash(before.copy))
        val again = Consolidation.apply(Consolidation.planned(Consolidation.Group(db.get(dentist.id)!!, listOf(db.get(tooth.id)!!))), db)!!
        db.clearMessages()
        assertEquals(false, Consolidation.undo(again, db))
        assertEquals(1, db.all().size)
    }

    /** Version 0.9 had no trash table. */
    @Test fun `an update keeps the notes in the app`() {
        choose(null)
        context.deleteDatabase("notes.db")
        context.openOrCreateDatabase("notes.db", Context.MODE_PRIVATE, null).use {
            it.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, body TEXT NOT NULL, updated_at INTEGER NOT NULL)")
            it.execSQL("INSERT INTO notes (title, body, updated_at) VALUES ('Gym', 'Monday', 1)")
            it.version = 1
        }
        val db = NotesDb(context)
        assertEquals("Monday", db.all().single().body)
        assertEquals(true, db.copyToTrash(db.all().single()) != null)
        // Nobody knows when that one was created, but a new one says so, also after a visit to the trash.
        assertEquals(null, db.all().single().created)
        val new = db.create("Dentist", "Friday")
        assertEquals(java.time.LocalDate.now(), new.created!!.toLocalDate())
        db.takeBack(new.id, db.toTrash(new)!!, replace = false)
        assertEquals(new.created, db.get(new.id)!!.created)
    }

    @Test fun `a vault that is gone is not made anew, and nothing is kept elsewhere`() {
        ShadowEnvironment.addExternalDir("phone")
        val controller = ChatController(context).also { it.onForeground() }
        compose.setContent { NotesChatUi(controller) }
        waitFor("Download model")
        vault.deleteRecursively()
        val unsent = sound(2, File(context.filesDir, "unsent"))
        controller.send("wifi is mango-4471")
        controller.onForeground()
        waitFor("can't be opened")
        shot("1-lost")
        assertEquals(false, vault.exists())
        assertEquals(true, unsent.isFile)
        assertEquals(emptyList<Any>(), NotesDb(context).all())
    }

    @Test fun `notes stay in the app until a vault is picked, and then move there when the user says so`() {
        choose(null)
        val db = NotesDb(context)
        val old = File(context.filesDir, "recordings")
        val linked = sound(3, old)
        val loose = File(old, "Voice 2026-12-24 080000.wav").apply { writeText("sound") }
        for ((title, body) in listOf("Gym" to "Monday\n![[${linked.name}]]", "Dentist" to "Friday 4 pm"))
            db.create(title, body)
        File(vault, "Dentist.md").writeText("Another note")
        val controller = ChatController(context).also { it.onForeground() }
        compose.setContent { NotesChatUi(controller) }
        compose.waitUntil(10_000) { controller.notes.value.size == 2 }
        assertEquals(0, controller.leftNotes.value)
        controller.useVault(vault.path)
        compose.waitUntil(10_000) { controller.leftNotes.value == 3 && !controller.busy.value }
        assertEquals(2, db.all().size)
        assertEquals(1, notes().all().size)
        controller.onForeground()
        compose.waitUntil(10_000) { controller.leftNotes.value == 3 }
        controller.moveLeftNotes()
        compose.waitUntil(10_000) { controller.leftNotes.value == 0 && !controller.busy.value }
        assertEquals(
            mapOf("Dentist" to "Another note", "Dentist 2" to "Friday 4 pm", "Gym" to "Monday\n![[${linked.name}]]", "Voice notes" to "![[${loose.name}]]"),
            notes().all().associate { it.title to timeless(it.body) },
        )
        assertEquals(setOf(linked.name, loose.name), recordings.list()!!.toSet())
        assertEquals(emptyList<File>(), old.listFiles()!!.toList())
        assertEquals(emptyList<Any>(), db.all())
    }

    @Test fun `buttons apply exactly what the cards show`() {
        val notes = chat()
        assertEquals("Paint: shade 7862\nPlumber comes Tuesday at 10", notes.get(1)!!.body)
        shot("2-waiting")
        compose.onNodeWithText("Change").performClick()
        waitFor("Changed")
        compose.onNodeWithText("Delete").performClick()
        waitFor("Deleted")
        compose.onNodeWithText("Undo").performClick()
        waitFor("Taken back")
        assertEquals("Paint: shade 7862\nPlumber comes Tuesday at 11", notes.get(1)!!.body)
        assertEquals("milk\neggs\nbread", notes.get(2)!!.body)
        assertNull(notes.get(3))
        shot("3-done")
    }

    @Test fun `renaming a note offers to update the instruction that names it`() {
        val db = NotesDb(context)
        val notes = notes()
        notes.create("Todo tasks", "call bank")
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
        assertEquals("Work list", notes.get(1)!!.title)
        assertEquals("Put all todo tasks in the note Todo tasks\nAnswer briefly", controller.instructions.value)
        shot("8-rename")
        compose.onNodeWithText("Change").performClick()
        compose.waitUntil(10_000) { controller.instructions.value.contains("Work list") }
        assertEquals("Put all todo tasks in the note Work list\nAnswer briefly", controller.instructions.value)
    }

    @Test fun `cancel changes nothing`() {
        val notes = chat()
        compose.onAllNodesWithText("Cancel")[0].performClick()
        waitFor("Nothing was changed")
        compose.onAllNodesWithText("Cancel")[0].performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Cancel").fetchSemanticsNodes().isEmpty() }
        assertEquals("Paint: shade 7862\nPlumber comes Tuesday at 10", notes.get(1)!!.body)
        assertEquals("mango-4471", notes.get(3)!!.body)
    }

    @Test fun `speech is only sent after the user checks it`() {
        val sent = mutableListOf<String>()
        var voice by mutableStateOf<VoiceState>(VoiceState.Listening(12))
        var transcript by mutableStateOf<String?>(null)
        var text by mutableStateOf("")
        var recording by mutableStateOf<File?>(null)
        compose.setContent {
            AppTheme {
                Surface {
                    InputBar(text, { text = it }, true, voice != VoiceState.Idle, voice, transcript, null, { transcript = null }, { sent += it; text = "" }, {}, {}, {}, {}, true, {}, recording, Player(context), { recording = null })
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
        val kept = File(recordings, unsent.name)
        controller.send("")
        compose.setContent { NotesChatUi(controller) }
        compose.waitUntil(10_000) { controller.notes.value.any { it.title == "Voice notes" } && !controller.busy.value }
        assertEquals(true, kept.isFile)
        assertNull(controller.recording.value)
        val card = controller.messages.value.last().cards.single() as Card.Added
        controller.undo(controller.messages.value.last().id, card.id)
        waitFor("Delete the recording too?")
        assertEquals(emptyList<Any>(), notes().all())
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
        assertEquals(true, File(vault, ".trash/${kept.name}").isFile)
    }

    @Test fun `a recording without an answer is kept when the chat is cleared`() {
        val unsent = sound(3, File(context.filesDir, "unsent"))
        val kept = File(recordings, unsent.name)
        val controller = ChatController(context)
        controller.send("")
        compose.waitUntil(10_000) { controller.notes.value.isNotEmpty() && !controller.busy.value }
        val message = controller.messages.value.last()
        controller.undo(message.id, message.cards.single().id)
        compose.waitUntil(10_000) { controller.messages.value.last().cards.size == 2 }
        controller.clearChat()
        compose.waitUntil(10_000) { controller.messages.value.isEmpty() && !controller.busy.value }
        assertEquals("![[${kept.name}]]", notes().all().single().body)
        assertEquals(true, kept.isFile)
    }

    @Test fun `removing or cancelling a recording asks first`() {
        val file = sound(4)
        var voice by mutableStateOf<VoiceState>(VoiceState.Idle)
        var removed = 0
        var cancelled = 0
        compose.setContent {
            AppTheme {
                InputBar("", {}, true, voice != VoiceState.Idle, voice, null, null, {}, {}, {}, {}, {}, { cancelled++ }, true, {}, file, Player(context), { removed++ })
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
        val kept = sound(4, recordings)
        val body = "Monday\n![[${kept.name}]]"
        val db = NotesDb(context)
        val notes = notes()
        val note = notes.create("Gym", body)
        val question = db.insertMessage(false, "Delete it?")
        db.updateMessage(question.copy(cards = listOf(Card.Proposal("p", Change.DeleteNote(note.id, "Gym", body)))))
        val controller = ChatController(context)
        compose.waitUntil(10_000) { controller.messages.value.isNotEmpty() }
        controller.confirm(question.id, "p")
        compose.waitUntil(10_000) { controller.messages.value.single().cards.size == 2 }
        assertEquals(emptyList<Any>(), notes().all())
        assertEquals(true, kept.isFile)
        controller.answerRecording(question.id, controller.messages.value.single().cards.last().id, delete = false)
        compose.waitUntil(10_000) { controller.notes.value.any { it.title == "Voice notes" } }
        assertEquals("![[${kept.name}]]", notes().all().single().body)
        assertEquals(true, kept.isFile)
    }

    @Test fun `answering another question leaves a waiting recording alone`() {
        val db = NotesDb(context)
        val notes = notes()
        val note = notes.create("Gym", "Monday")
        val question = db.insertMessage(false, "Delete it?")
        db.updateMessage(question.copy(cards = listOf(Card.Proposal("p", Change.DeleteNote(note.id, "Gym", "Monday")))))
        val unsent = sound(4, File(context.filesDir, "unsent"))
        val controller = ChatController(context)
        controller.send("yes")
        compose.waitUntil(10_000) { controller.messages.value.size == 3 && !controller.busy.value }
        assertEquals(emptyList<Any>(), notes().all())
        assertEquals(true, unsent.isFile)
        assertEquals(unsent, controller.recording.value)
    }

    @Test fun `a recording is not lost when the model can't file it`() {
        sound(5, File(context.filesDir, "unsent"))
        val controller = ChatController(context)
        controller.send("call the plumber")
        compose.waitUntil(10_000) { controller.notes.value.isNotEmpty() && !controller.busy.value }
        val body = notes().all().single().body
        assertEquals(true, body.contains(": call the plumber\n![[Voice 2026-12-25 200612.wav]]"))
        compose.setContent {
            CompositionLocalProvider(LocalRecordings provides RecordingAccess(controller.player, controller::findRecording)) {
                AppTheme { NoteScreen(controller.notes.value.single(), {}) }
            }
        }
        waitFor("Recording  0:05")
        waitFor("Created ")
        shot("9-note")
    }

    @Test fun `each message is a new task unless the user wants it otherwise`() {
        fun said(id: Long, user: Boolean, text: String, vararg cards: Card, new: Boolean = false) = dev.noteschat.data.ChatMessage(id, user, text, cards.toList(), 0, new)
        fun starts(on: Boolean, messages: List<dev.noteschat.data.ChatMessage>) = dev.noteschat.data.startsTask(messages, on)
        fun seen(messages: List<dev.noteschat.data.ChatMessage>) = dev.noteschat.data.contextOf(messages).map { it.id }
        val chat = listOf(said(1, true, "a", new = true), said(2, false, "b"), said(3, true, "add milk", new = true), said(4, false, "Saved.", Card.Duplicate("d", 1, "N", "x")))
        assertTrue(starts(false, chat) && !starts(true, chat))
        assertEquals(listOf(3L, 4L), seen(chat)) // Only what is below the last dotted line.
        val question = chat + said(5, true, "move it", new = true) + said(6, false, "Which one do you mean?\n\n" + dev.noteschat.core.Agent.NOTHING_DONE)
        assertTrue(!starts(false, question)) // The answer needs its question.
        assertEquals(listOf(5L, 6L), seen(question))
        assertEquals(listOf(7L, 8L, 9L, 10L), seen((1L..10L).map { said(it, it % 2 == 1L, "x") }))
        NotesDb(context).insertMessage(true, "hello")
        val controller = ChatController(context)
        compose.setContent { AppTheme { Surface { androidx.compose.foundation.layout.Column { dev.noteschat.ui.Composer(true, false, false, controller) } } } }
        waitFor("New task each time")
        shot("24-new-task")
        val switch = compose.onNodeWithText("New task each time")
        switch.assertIsOn().performClick()
        switch.assertIsOff()
        shot("25-earlier-messages")
        assertTrue(ChatController(context).useEarlier.value)
        switch.performClick()
        switch.assertIsOn()
        assertTrue(!ChatController(context).useEarlier.value)
    }

    @Test fun `a dotted line shows where a new task starts`() {
        val db = NotesDb(context)
        db.insertMessage(true, "add milk to the shopping list", newTask = true)
        db.insertMessage(false, "Saved.")
        val controller = ChatController(context)
        controller.pretend(ModelState.Failed("no model in a test"))
        compose.setContent { AppTheme { Surface { NotesChatUi(controller) } } }
        waitFor("Saved.")
        // Not at the top of the chat, and not after the newest answer.
        compose.onAllNodesWithContentDescription("New task").assertCountEquals(0)
        fun send(text: String, messages: Int) {
            controller.send(text)
            compose.waitUntil(10_000) { controller.messages.value.size == messages && !controller.busy.value }
            compose.waitForIdle()
        }
        send("when is the dentist?", 4)
        compose.onAllNodesWithContentDescription("New task").assertCountEquals(1)
        controller.useEarlierMessages(true)
        send("and where is it?", 6)
        compose.onAllNodesWithContentDescription("New task").assertCountEquals(1)
        shot("26-task-line")
        assertEquals(listOf(true, false, true, false, false, false), ChatController(context).let { again ->
            compose.waitUntil(10_000) { again.messages.value.size == 6 }
            again.messages.value.map { it.newTask }
        })
        // A typed answer to a card goes on with the task of the card.
        controller.useEarlierMessages(false)
        val note = notes().create("Old", "x")
        db.updateMessage(db.insertMessage(false, "Delete it?").copy(cards = listOf(Card.Proposal("p", Change.DeleteNote(note.id, "Old", "x")))))
        val later = ChatController(context)
        compose.waitUntil(10_000) { later.messages.value.size == 7 }
        later.send("no")
        compose.waitUntil(10_000) { later.messages.value.size == 9 && !later.busy.value }
        assertEquals(false, later.messages.value[7].newTask)
    }

    @Test fun `a photo is cropped, waits with the message, and is kept with the note`() {
        val picture = android.graphics.Bitmap.createBitmap(800, 600, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(picture).apply {
            drawColor(0xFF8A6A4A.toInt())
            drawRect(200f, 150f, 600f, 450f, android.graphics.Paint().apply { color = 0xFFFFEF7A.toInt() })
            drawText("दूध 2 लीटर", 240f, 300f, android.graphics.Paint().apply { textSize = 60f })
        }
        val file = File(context.cacheDir, "shared.png").apply { outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        val controller = ChatController(context)
        controller.pretend(ModelState.Failed("no model in a test"))
        compose.setContent { NotesChatUi(controller) }
        controller.openPhoto(android.net.Uri.fromFile(file))
        compose.waitUntil(10_000) { controller.cropping.value != null || controller.voiceProblem.value != null }
        assertEquals(null, controller.voiceProblem.value)
        waitFor("Drag the corners to the part that you want")
        shot("27-crop")
        compose.onNodeWithText("Turn").performClick()
        compose.waitUntil(10_000) { controller.cropping.value!!.photo.width == 600 }
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(null, controller.cropping.value)
        assertTrue(file.isFile) // The one in the gallery stays.

        controller.openPhoto(android.net.Uri.fromFile(file))
        compose.waitUntil(10_000) { controller.cropping.value != null }
        controller.usePhoto(dev.noteschat.core.CropBox(0.25f, 0.25f, 0.75f, 0.75f))
        compose.waitUntil(10_000) { controller.recording.value != null }
        val kept = controller.recording.value!!
        assertTrue(Recordings.isPhoto(kept.name))
        android.graphics.BitmapFactory.decodeFile(kept.path).let { assertEquals(400 to 300, it.width to it.height) }
        assertEquals(kept, ChatController(context).recording.value) // After a restart.
        // One message carries one of them.
        controller.openPhoto(android.net.Uri.fromFile(file))
        assertTrue("one photo or recording" in controller.voiceProblem.value.orEmpty())
        waitFor("Read text")
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().isNotEmpty() }
        shot("28-photo-waits")

        controller.send("")
        compose.waitUntil(10_000) { controller.notes.value.any { it.title == "Photos" } && !controller.busy.value }
        assertEquals("(photo)", controller.messages.value.first { it.fromUser }.text)
        assertTrue(File(vault, "Images/${kept.name}").isFile && !kept.exists())
        assertTrue("![[${kept.name}]]" in notes().all().single { it.title == "Photos" }.body)
        waitFor("The photo is saved.")
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().isNotEmpty() }
        shot("29-photo-saved")
    }

    @Test fun `a photo note makes no reminder, and has its time beside it`() {
        val picture = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF6A8A4A.toInt()) }
        val file = File(context.cacheDir, "shared.png").apply { outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val controller = ChatController(context)
        controller.pretend(ModelState.Failed("no model in a test"))
        compose.setContent { NotesChatUi(controller) }
        controller.openPhoto(android.net.Uri.fromFile(file))
        waitFor("Drag the corners")
        compose.onNodeWithText("Next").performClick()
        shot("32-photo-note")
        compose.onNodeWithText("Photo note").performClick()
        waitFor("Write a caption if you like")
        assertEquals(true, ChatController(context).photoNote.value) // After a restart.
        compose.onNodeWithText("Caption").performTextInput("Parking tomorrow at 4 pm")
        compose.waitForIdle()
        shot("33-caption")
        compose.onNodeWithContentDescription("Send").performClick()
        waitFor("The photo is saved. The caption is as you typed it.") // There is no model to correct it.
        compose.waitUntil(10_000) { !controller.busy.value }
        val note = notes().all().single()
        assertEquals("Photos", note.title)
        assertTrue(note.body, note.body.matches(Regex("Parking tomorrow at 4 pm\n!\\[\\[Photo [\\d -]+\\.jpg]] \\d+ \\w{3} \\d{4}, \\d+:\\d\\d [ap]m")))
        assertEquals(false, controller.photoNote.value)
        val reply = controller.messages.value.last()
        controller.undo(reply.id, reply.cards.single().id)
        compose.waitUntil(10_000) { notes().all().isEmpty() }
    }

    @Test fun `a finger draws too, but not while the pen is near`() {
        val picture = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFFEF7A.toInt()) }
        var drawn by mutableStateOf(emptyList<PenStroke>())
        compose.setContent { AppTheme { CropScreen(picture, false, true, drawn, { drawn = drawn + it }, {}, {}, { _, _ -> }, {}) } }
        compose.onNodeWithText("Next").performClick()
        waitFor("Draw with the S Pen or a finger")
        val area = compose.onNodeWithContentDescription("Photo to draw on").fetchSemanticsNode()
        val view = (area.root as androidx.compose.ui.platform.ViewRootForTest).view
        var now = android.os.SystemClock.uptimeMillis()
        var began = now
        fun event(pen: Boolean, action: Int, x: Float) {
            now += 16
            if (action == android.view.MotionEvent.ACTION_DOWN) began = now
            val pointer = android.view.MotionEvent.PointerProperties().apply { id = 0; toolType = if (pen) android.view.MotionEvent.TOOL_TYPE_STYLUS else android.view.MotionEvent.TOOL_TYPE_FINGER }
            val at = android.view.MotionEvent.PointerCoords().apply { this.x = area.boundsInRoot.left + area.boundsInRoot.width * x; y = area.boundsInRoot.center.y; pressure = 1f; size = 1f }
            val source = if (pen) android.view.InputDevice.SOURCE_STYLUS else android.view.InputDevice.SOURCE_TOUCHSCREEN
            val e = android.view.MotionEvent.obtain(began, now, action, 1, arrayOf(pointer), arrayOf(at), 0, 0, 1f, 1f, 0, 0, source, 0)
            compose.runOnUiThread { if (action >= android.view.MotionEvent.ACTION_HOVER_MOVE) view.dispatchGenericMotionEvent(e) else view.dispatchTouchEvent(e) }
            compose.waitForIdle()
        }
        fun line(pen: Boolean) {
            event(pen, android.view.MotionEvent.ACTION_DOWN, 0.3f)
            event(pen, android.view.MotionEvent.ACTION_MOVE, 0.5f)
            event(pen, android.view.MotionEvent.ACTION_UP, 0.5f)
        }
        line(pen = false)
        assertEquals(1, drawn.size)
        line(pen = false) // At once again.
        assertEquals(2, drawn.size)
        // The pen only hovers, and the hand comes down.
        event(true, android.view.MotionEvent.ACTION_HOVER_ENTER, 0.4f)
        event(true, android.view.MotionEvent.ACTION_HOVER_MOVE, 0.45f)
        event(true, android.view.MotionEvent.ACTION_HOVER_EXIT, 0.45f)
        line(pen = false)
        assertEquals(2, drawn.size)
        line(pen = true)
        assertEquals(3, drawn.size)
        now += 4_000
        line(pen = false)
        assertEquals(3, drawn.size)
        // The pen is put away.
        now += 6_000
        line(pen = false)
        assertEquals(4, drawn.size)
        // The hand touches first, then Android takes that touch back because the pen comes.
        event(false, android.view.MotionEvent.ACTION_DOWN, 0.6f)
        event(false, android.view.MotionEvent.ACTION_MOVE, 0.7f)
        event(false, android.view.MotionEvent.ACTION_CANCEL, 0.7f)
        assertEquals(4, drawn.size)
        line(pen = true)
        assertEquals(5, drawn.size)
        assertEquals(2, drawn.last().points.size)
    }

    @Test fun `without a pen, a finger draws`() {
        val picture = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFFEF7A.toInt()) }
        var drawn by mutableStateOf(emptyList<PenStroke>())
        compose.setContent { AppTheme { CropScreen(picture, false, Phone.hasPen(context), drawn, { drawn = drawn + it }, {}, {}, { _, _ -> }, {}) } }
        compose.onNodeWithText("Next").performClick()
        waitFor("Draw with your finger")
        compose.onNodeWithContentDescription("Photo to draw on").performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(60f, 0f))
            moveBy(androidx.compose.ui.geometry.Offset(0f, 60f))
            up()
        }
        compose.waitForIdle()
        assertEquals(3, drawn.single().points.size)
    }

    @Test fun `a backup moves instructions, names and settings, and only adds`() {
        val file = File(context.cacheDir, "backup.json")
        val uri = android.net.Uri.fromFile(file)
        file.createNewFile()
        val old = ChatController(context)
        old.saveInstructions("Keep milk in the shopping list\nAnswer briefly")
        old.saveNames("Ishaan, Zoya")
        old.useReasoning(false)
        old.useEarlierMessages(true)
        old.saveBackup(uri)
        compose.waitUntil(10_000) { old.backupState.value.startsWith("Saved") }
        // As on a phone that has some already.
        old.saveInstructions("answer briefly\nWrite dates in words")
        old.saveNames("Meher")
        old.useReasoning(true)
        old.useEarlierMessages(false)
        val controller = ChatController(context)
        compose.setContent { AppTheme { dev.noteschat.ui.BackupDialog(controller) {} } }
        waitFor("Save a backup")
        shot("34-backup")
        controller.openBackup(uri)
        waitFor("2 instructions, 2 names")
        assertEquals("answer briefly\nWrite dates in words", controller.instructions.value) // Nothing before the answer.
        shot("35-restore")
        compose.onNodeWithText("Restore").performClick()
        waitFor("Restored.")
        assertEquals("answer briefly\nWrite dates in words\nKeep milk in the shopping list", controller.instructions.value)
        assertEquals(listOf("Meher", "Ishaan", "Zoya"), controller.names.value.lines())
        assertEquals(false to true, controller.reasoning.value to controller.useEarlier.value)
        assertEquals(controller.instructions.value, ChatController(context).instructions.value)
        file.writeText("{\"app\": \"Other\"}")
        controller.openBackup(uri)
        waitFor("not a backup of Notes Chat")
        val full = "x".repeat(1190)
        assertEquals(full to 1, dev.noteschat.data.Backup.addRules(full, "Answer in Hindi please"))
    }

    @Test fun `only a Xiaomi phone gets the hint about its settings, and only once`() {
        fun hint() = ChatController(context).backgroundHint.value
        assertEquals(false, hint())
        org.robolectric.shadows.ShadowBuild.setManufacturer("Xiaomi")
        val controller = ChatController(context)
        controller.pretend(ModelState.Failed("no model in a test"))
        compose.setContent { NotesChatUi(controller) }
        compose.onNodeWithText("Change that").performClick()
        waitFor("No restrictions")
        shot("36-background")
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Change that").assertDoesNotExist()
        assertEquals(false, hint())
        compose.onNodeWithContentDescription("More").performClick()
        waitFor("Keep the app running")
    }

    @Test fun `a photo is first cropped with a finger and then drawn on with the pen`() {
        org.robolectric.Shadows.shadowOf(context.packageManager).setSystemFeature("com.sec.feature.spen_usp", true)
        val picture = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFFEF7A.toInt()) }
        val file = File(context.cacheDir, "shared.png").apply { outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val controller = ChatController(context)
        controller.pretend(ModelState.Failed("no model in a test"))
        compose.setContent { NotesChatUi(controller) }
        controller.openPhoto(android.net.Uri.fromFile(file))
        /** From and to as fractions of the area that shows the photo. */
        fun drag(tool: Int, fromX: Float, fromY: Float, toX: Float, toY: Float) {
            val area = compose.onNode(androidx.compose.ui.test.hasContentDescription("Photo to", substring = true)).fetchSemanticsNode()
            val view = (area.root as androidx.compose.ui.platform.ViewRootForTest).view
            val bounds = area.boundsInRoot
            val start = android.os.SystemClock.uptimeMillis()
            for (i in 0..11) {
                val action = when (i) { 0 -> android.view.MotionEvent.ACTION_DOWN; 11 -> android.view.MotionEvent.ACTION_UP; else -> android.view.MotionEvent.ACTION_MOVE }
                val part = minOf(i, 10) / 10f
                val pointer = android.view.MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
                val at = android.view.MotionEvent.PointerCoords().apply {
                    x = bounds.left + bounds.width * (fromX + (toX - fromX) * part); y = bounds.top + bounds.height * (fromY + (toY - fromY) * part); pressure = 1f; size = 1f
                }
                val source = if (tool == android.view.MotionEvent.TOOL_TYPE_STYLUS) android.view.InputDevice.SOURCE_STYLUS else android.view.InputDevice.SOURCE_TOUCHSCREEN
                compose.runOnUiThread {
                    view.dispatchTouchEvent(android.view.MotionEvent.obtain(start, start + i * 16L, action, 1, arrayOf(pointer), arrayOf(at), 0, 0, 1f, 1f, 0, 0, source, 0))
                }
                compose.waitForIdle()
            }
        }
        val finger = android.view.MotionEvent.TOOL_TYPE_FINGER
        val pen = android.view.MotionEvent.TOOL_TYPE_STYLUS
        val drawn = { controller.cropping.value!!.drawn }
        // First only the crop: the right edge goes to the middle.
        waitFor("Drag the corners")
        compose.onAllNodesWithContentDescription("Red").assertCountEquals(0)
        drag(finger, 0.98f, 0.5f, 0.5f, 0.5f)
        assertEquals(0, drawn().size)
        compose.onNodeWithText("Next").performClick()
        // Then only the drawing.
        waitFor("Draw with the S Pen or a finger")
        drag(pen, 0.2f, 0.45f, 0.8f, 0.45f)
        assertEquals(PenStroke.Color.RED, drawn().single().color)
        val end = drawn().single().points.last().x
        assertTrue("$end", end in 0.3f..0.5f) // In the left half of the whole photo.
        compose.onNodeWithContentDescription("White").performClick()
        drag(pen, 0.2f, 0.55f, 0.8f, 0.55f)
        drag(pen, 0.5f, 0.45f, 0.5f, 0.55f)
        drag(finger, 0.3f, 0.5f, 0.7f, 0.5f) // The hand that holds the pen.
        assertEquals(listOf(PenStroke.Color.RED, PenStroke.Color.WHITE, PenStroke.Color.WHITE), drawn().map { it.color })
        shot("30-draw")
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertEquals(2, drawn().size)
        compose.onNodeWithText("Back").performClick()
        waitFor("Drag the corners")
        shot("31-crop-again")
        // A drawing is not lost by a slip.
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Keep").performClick()
        compose.onNodeWithText("Next").performClick()
        val red = drawn().first().points[5].let { (it.x * 800).toInt() to (it.y * 600).toInt() }
        compose.onNodeWithText("Read text").performClick()
        compose.waitUntil(10_000) { controller.recording.value != null }
        val kept = android.graphics.BitmapFactory.decodeFile(controller.recording.value!!.path)
        assertTrue("${kept.width} ${kept.height}", kept.width in 330..480 && kept.height == 600)
        val pixel = kept.getPixel(red.first, red.second)
        assertTrue("%x".format(pixel), android.graphics.Color.red(pixel) > 180 && android.graphics.Color.green(pixel) < 80)
        assertEquals(0xFFFFEF7A.toInt(), android.graphics.BitmapFactory.decodeFile(file.path).getPixel(red.first, red.second)) // The one in the gallery stays as it was.
    }

    @Test fun `a photo that can't be opened is only reported`() {
        val file = File(context.cacheDir, "broken.jpg").apply { writeText("no picture") }
        val controller = ChatController(context)
        controller.openPhoto(android.net.Uri.fromFile(file))
        compose.waitUntil(10_000) { controller.voiceProblem.value != null }
        assertTrue("could not be opened" in controller.voiceProblem.value!! && controller.cropping.value == null)
    }

    @Test fun `text from a photo is never called speech`() {
        var transcript by mutableStateOf<String?>(null)
        var text by mutableStateOf("")
        var voice by mutableStateOf<VoiceState>(VoiceState.Reading)
        var attached by mutableStateOf<File?>(File(context.cacheDir, "Photo 2026-12-28 225700.jpg").apply { writeText("x") })
        compose.setContent {
            AppTheme {
                Surface {
                    InputBar(text, { text = it }, true, voice != VoiceState.Idle, voice, transcript, null, { transcript = null }, { text = "" }, {}, {}, {}, {}, true, {}, attached, Player(context), { attached = null })
                }
            }
        }
        waitFor("Reading the photo")
        transcript = "Call plumber"
        voice = VoiceState.Idle
        waitFor("Read from a photo.")
        // Only the text is wanted, so the photo is removed.
        attached = null
        compose.waitForIdle()
        waitFor("Read from a photo.")
        compose.onAllNodesWithText("speech", substring = true).assertCountEquals(0)
        transcript = "kal subah"
        waitFor("Written from speech and read from a photo.")
        compose.onNodeWithContentDescription("Send").performClick()
        transcript = "again"
        waitFor("Written from speech. Check it")
    }

    @Test fun `a message sent early says what it waits for`() {
        val controller = ChatController(context)
        val question = NotesDb(context).run { listOf(insertMessage(true, "milk"), insertMessage(false, "")) }
        var loading by mutableStateOf(true)
        compose.setContent { AppTheme { Messages(question, true, controller, {}, Modifier.fillMaxSize(), loading) } }
        waitFor("Loading the model…")
        loading = false
        waitFor("Thinking…")
    }

    @Test fun `speech can be recorded before the model is loaded`() {
        var spoken = 0
        var voice by mutableStateOf<VoiceState>(VoiceState.Idle)
        compose.setContent {
            AppTheme { InputBar("", {}, true, voice != VoiceState.Idle, voice, null, null, {}, {}, {}, { spoken++ }, {}, {}, false, {}, null, Player(context), {}, loading = true) }
        }
        compose.onNodeWithContentDescription("Speak").performClick()
        assertEquals(1, spoken)
        voice = VoiceState.Writing
        waitFor("Next: writing down what you said")
    }

    @Test fun `the wait for the model ends when it is loaded, has failed or is stopped`() = kotlinx.coroutines.runBlocking {
        suspend fun ends(change: (kotlinx.coroutines.flow.MutableStateFlow<ModelState>, kotlinx.coroutines.flow.MutableStateFlow<Boolean>) -> Unit): Boolean {
            val model = kotlinx.coroutines.flow.MutableStateFlow<ModelState>(ModelState.Checking)
            val stopped = kotlinx.coroutines.flow.MutableStateFlow(false)
            val result = kotlinx.coroutines.CompletableDeferred<Boolean>()
            val job = launch(kotlinx.coroutines.Dispatchers.Default) { result.complete(waitForModel(model, stopped)) }
            kotlinx.coroutines.delay(30)
            model.value = ModelState.Loading(first = false)
            kotlinx.coroutines.delay(30)
            assertEquals(false, result.isCompleted)
            change(model, stopped)
            return result.await().also { job.join() }
        }
        assertEquals(true, ends { model, _ -> model.value = ModelState.Ready })
        assertEquals(false, ends { model, _ -> model.value = ModelState.Failed("x") })
        assertEquals(false, ends { _, stopped -> stopped.value = true })
    }

    @Test fun `the menu opens`() {
        val controller = ChatController(context)
        controller.pretend(ModelState.Loading(first = false))
        compose.setContent { NotesChatUi(controller) }
        compose.onNodeWithContentDescription("More").performClick()
        waitFor("Consolidate notes")
        assertEquals(0, compose.onAllNodesWithText("Logs").fetchSemanticsNodes().size)
        compose.onNodeWithText("Settings").performClick()
        for (name in listOf("Instructions", "Family and Friends", "Obsidian vault", "Model: Gemma 4 E4B", "Backup and Restore", "Logs", "YouTube Music (test)", "Check for updates")) compose.onNodeWithText(name).assertExists()
        compose.onNodeWithText("Version ${controller.updates.installed}").assertExists().assertHasNoClickAction()
        shot("50-settings")
        for ((name, shows) in listOf("Backup and Restore" to "For a new phone. The file", "Logs" to "Delete logs")) {
            compose.onNodeWithText(name).performClick()
            waitFor(shows)
            compose.onNodeWithText("Close").performClick()
        }
        // Back from a page of the settings leads to the settings, and from there to the chat.
        compose.onNodeWithText("Instructions").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Family and Friends").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("More").assertExists()
    }

    @Test fun `updating is offered only if there is a newer version`() {
        var newest = "0.1"
        val updates = dev.noteschat.data.Updates(context, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO), open = { url ->
            object : java.net.HttpURLConnection(java.net.URI(url).toURL()) {
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getResponseCode() = 200
                override fun getInputStream() = """{"tag_name":"v$newest","assets":[{"name":"a.apk","size":23000000,"digest":"sha256:${"a".repeat(64)}","browser_download_url":"https://github.com/varun729/NotesChat/releases/download/v$newest/a.apk"}]}""".byteInputStream()
            }
        })
        compose.setContent { AppTheme { dev.noteschat.ui.UpdateDialog(updates) {} } }
        waitFor("This is the newest version.")
        compose.onNodeWithText("Update").assertIsNotEnabled()
        newest = "99.0"
        compose.onNodeWithText("Check again").performClick()
        waitFor("Version 99.0 is available (23 MB).")
        compose.onNodeWithText("Update").assertIsEnabled()
        shot("51-update")
    }

    @Test fun `only the first load is called a preparation`() {
        var state by mutableStateOf<ModelState>(ModelState.Loading(first = true))
        compose.setContent { AppTheme { dev.noteschat.ui.ModelLine(state) {} } }
        waitFor("Preparing the model for this phone")
        state = ModelState.Loading(first = false)
        waitFor("Loading the model. You can already write or speak.")
        state = ModelState.Loading(first = false, usual = 40)
        waitFor("usually about 40 seconds")
    }

    @Test fun `the text in the input box stays until the message is stored`() {
        val controller = ChatController(context)
        controller.write("half a thought")
        assertEquals("half a thought", ChatController(context).draft.value) // After a restart.
        vault.deleteRecursively()
        controller.send("half a thought")
        assertEquals("half a thought", controller.draft.value)
        File(vault, ".obsidian").mkdirs()
        controller.send("half a thought")
        compose.waitUntil(10_000) { controller.messages.value.size == 2 && !controller.busy.value }
        assertEquals("", controller.draft.value)
    }

    @Test fun `a message that was cut off is offered again`() {
        val db = NotesDb(context)
        db.insertMessage(true, "dentist tomorrow at 5")
        db.insertMessage(false, "")
        val controller = ChatController(context)
        compose.waitUntil(10_000) { controller.draft.value.isNotEmpty() && controller.messages.value.last().text.isNotEmpty() }
        assertTrue("closed before this was finished" in controller.messages.value.last().text)
        assertEquals("dentist tomorrow at 5", controller.draft.value)
        db.insertMessage(true, "and a haircut")
        val again = ChatController(context)
        compose.waitUntil(10_000) { again.messages.value.size == 4 }
        assertTrue("Please send the message again" in again.messages.value.last().text)
        assertEquals("dentist tomorrow at 5", again.draft.value)
        val third = ChatController(context)
        compose.waitUntil(10_000) { third.messages.value.isNotEmpty() }
        assertEquals(4, third.messages.value.size)
    }

    @Test fun `a card that can't be read does not close the app`() {
        val db = NotesDb(context)
        val id = db.insertMessage(false, "Hello").id
        val good = dev.noteschat.data.CardJson.encode(listOf(Card.Duplicate("d", 1, "N", "x"))).trim('[', ']')
        db.writableDatabase.execSQL("UPDATE messages SET cards = ? WHERE id = ?", arrayOf<Any>("[{\"type\":\"hologram\",\"id\":\"x\"},$good]", id))
        val broken = db.insertMessage(false, "Second").id
        db.writableDatabase.execSQL("UPDATE messages SET cards = 'nonsense' WHERE id = ?", arrayOf<Any>(broken))
        val controller = ChatController(context)
        compose.waitUntil(10_000) { controller.messages.value.size == 2 }
        assertTrue(controller.messages.value.all { "can't be shown" in it.text })
        assertEquals("d", controller.messages.value.first().cards.single().id)
    }

    @Test fun `a recording that no note knew when the app ended goes to the voice notes`() {
        val sound = sound(3, recordings)
        val settings = context.getSharedPreferences("notes", Context.MODE_PRIVATE)
        settings.edit().putString("unfiled_recording", "![[${sound.name}]]").commit()
        val controller = ChatController(context)
        compose.waitUntil(10_000) { controller.notes.value.any { it.title == "Voice notes" } }
        assertTrue(sound.name in notes().all().single().body)
        compose.waitUntil(10_000) { !settings.contains("unfiled_recording") }
    }

    @Test fun `exact numbers are given up only when memory may be the reason`() {
        val settings = context.getSharedPreferences("notes", Context.MODE_PRIVATE)
        val manager = org.robolectric.Shadows.shadowOf(context.getSystemService(android.app.ActivityManager::class.java))
        fun after(reason: Int): ChatController {
            settings.edit().putBoolean("trying_precise", true).putBoolean("precise", true).commit()
            manager.addApplicationExitInfo(context.packageName, 1, reason, 0)
            return ChatController(context)
        }
        assertEquals(true, after(android.app.ApplicationExitInfo.REASON_USER_REQUESTED).precise.value)
        val lost = after(android.app.ApplicationExitInfo.REASON_LOW_MEMORY)
        assertEquals(false, lost.precise.value)
        assertTrue("Exact numbers" in lost.modelNotice.value.orEmpty())
    }

    @Test fun `a rewritten set of rules shows what may be missing, and waits`() {
        val db = NotesDb(context)
        val notes = notes()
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
        val notes = notes()
        val shopping = notes.create("Shopping list", "milk\neggs")
        val dentist = notes.create("Dentist", "Friday 1 January at 4 pm")
        val new = notes.create("Dentist visit", "Dentist is on 1 January at 5 pm")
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
        assertEquals(3, notes().all().size)
        compose.onNodeWithText("Replace").performClick()
        waitFor("Replaced")
        compose.onNodeWithText("Add it again").performClick()
        waitFor("Added again")
        val saved = notes().all().associate { it.title to timeless(it.body) }
        assertEquals(mapOf("Shopping list" to "milk\neggs\nmilk", "Dentist" to "Dentist is on 1 January at 5 pm"), saved)
    }

    @Test fun `a plan changes nothing until it is confirmed, joins only what is chosen, and can be undone`() {
        val db = NotesDb(context)
        val notes = notes()
        val dentist = notes.create("Dentist", "Friday 4 pm")
        val tooth = notes.create("Tooth", "Ask about fees")
        val car = notes.create("Car", "Tyres 33 psi")
        val service = notes.create("Car service", "12 January")
        val groups = listOf(Consolidation.Group(dentist, listOf(tooth)), Consolidation.Group(car, listOf(service)))
        val message = db.insertMessage(false, Consolidation.summary(12, 7, groups, vault = true))
        db.updateMessage(message.copy(cards = listOf(Card.Plan("p", groups.map(Consolidation::planned)))))
        fun state() = notes().all().associate { it.title to timeless(it.body) }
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

    @Test fun `with a vault, the plan first moves the notes left in the app and then joins them with the others`() {
        val db = NotesDb(context)
        File(vault, "Health").mkdirs()
        File(vault, "Health/Dentist.md").writeText("Friday 4 pm\n")
        File(vault, "Car.md").writeText("Tyres 33 psi\n")
        db.create("Tooth", "Ask about fees")
        db.create("Car", "Service on 12 January")
        db.create("Wifi", "mango-4471")
        val alike = object : Meaning {
            override fun scores(text: String, lines: List<String>) = DoubleArray(lines.size) { if ("Dentist" in lines[it] && "Tooth" in text) 0.9 else 0.1 }
        }
        val all = Consolidation.together(notes().all(), db.all(), alike)
        assertEquals(mapOf("Tooth" to "Health", "Car" to "", "Wifi" to ""), all.filter { it.id < 0 }.associate { it.title to it.folder })
        val groups = listOf("Health", "").map { folder ->
            Consolidation.group(all.filter { it.folder == folder && it.title != "Wifi" }) { false }!!
        }
        val message = db.insertMessage(false, Consolidation.summary(5, 3, groups, vault = true, move = 3))
        db.updateMessage(message.copy(cards = listOf(Card.Plan("p", groups.map(Consolidation::planned), move = 3))))
        val controller = ChatController(context)
        compose.setContent { NotesChatUi(controller) }
        waitFor("Move and join all")
        shot("16-move")
        assertEquals(3, db.all().size)
        assertEquals(2, notes().all().size)
        compose.onNodeWithText("Move and join all").performClick()
        waitFor("Moved 3 notes to the vault. Joined 4 notes into 2.")
        assertEquals(emptyList<Any>(), db.all())
        assertEquals("Friday 4 pm\n\n## Tooth\n\nAsk about fees\n", timeless(File(vault, "Health/Dentist.md").readText()))
        assertEquals("Tyres 33 psi\n\n## Car\n\nService on 12 January\n", timeless(File(vault, "Car.md").readText()))
        assertTrue(File(vault, "Wifi.md").readText().matches(Regex("---\ncreated: \\d{4}-\\d\\d-\\d\\dT[\\d:]{8}\n---\nmango-4471"))) // With the time from the app.
        compose.onNodeWithText("Undo").performClick()
        waitFor("now all in the vault")
        assertEquals(setOf("Dentist", "Car", "Tooth", "Car 2", "Wifi"), notes().all().map { it.title }.toSet())
    }

    @Test fun `names are saved in the app`() {
        val controller = ChatController(context)
        controller.saveInstructions("Homework of Ishaan goes in School")
        compose.setContent { NotesChatUi(controller) }
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Family and Friends").performClick()
        compose.onNodeWithText("Family, friends, places").performTextReplacement("Kavya\nAyush")
        shot("14-names")
        compose.onNodeWithText("Save").performClick()
        assertEquals("Kavya\nAyush", ChatController(context).names.value)
    }

    /** The file and key names were set in version 0.2. Renaming them would lose the instructions in an update. */
    @Test fun `instructions survive an update and never go to the vault`() {
        val other = File(context.cacheDir, "other").apply { File(this, ".obsidian").mkdirs() }
        context.getSharedPreferences("instructions", Context.MODE_PRIVATE).edit().putString("text", "Answer in Hinglish").commit()
        val controller = ChatController(context)
        assertEquals("Answer in Hinglish", controller.instructions.value)
        controller.useVault(other.path)
        compose.waitUntil(10_000) { controller.vault.value == other.path && !controller.busy.value }
        controller.saveInstructions("Answer in English")
        assertEquals("Answer in English", ChatController(context).instructions.value)
        controller.useVault(vault.path)
        compose.waitUntil(10_000) { controller.vault.value == vault.path && !controller.busy.value }
        assertEquals("Answer in English", controller.instructions.value)
        assertEquals(emptyList<File>(), (vault.walkTopDown() + other.walkTopDown()).filter { it.isFile }.toList())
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
