package dev.noteschat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** What the user says or taps, and what the app then does. */
internal class Example(val say: String, val happens: String, val tap: Boolean = false)

internal class TutorialPage(val title: String, val text: String, val examples: List<Example>, val note: String? = null)

internal val TUTORIAL = listOf(
    TutorialPage(
        "Write it down",
        "Type anything, in English, Hindi or a mix. It goes in the right note by itself, and each new note gets its date and time.",
        listOf(
            Example("Milk aur eggs lana hai", "Added to your shopping list"),
            Example("Wifi router is model AX55", "Saved in a matching note, or a new one"),
        ),
        "Undo stays on the card for three hours. If you have the same line already, the app tells you.",
    ),
    TutorialPage(
        "Ask, and change",
        "Ask about your notes as you would ask a person. Changes always wait for your yes.",
        listOf(
            Example("Which router do we have?", "Answers from your notes"),
            Example("Eggs aa gaye", "Shows the line to remove, and waits for you"),
            Example("Rename Shopping to Groceries", "Waits for you too"),
        ),
        "To refer to your last message, such as \"and when is it?\", first turn off New task each time above the input box.",
    ),
    TutorialPage(
        "Speak",
        "Talk in Hindi, English or both, for up to three minutes. Check the words before you send them.",
        listOf(
            Example("Microphone", "Your words appear in the input box", tap = true),
            Example("Keep the recording", "Also keeps the sound in the note, up to 30 seconds", tap = true),
        ),
        "If a name comes out wrong, add it in Settings under Family and Friends.",
    ),
    TutorialPage(
        "Use photos",
        "Take a photo, choose one, or share one to Notes Chat from another app. Crop it, and draw on it if you like.",
        listOf(
            Example("Read text", "Puts the text of a sticky note or sign in the input box", tap = true),
            Example("Photo note", "Keeps the photo, with a caption if you like", tap = true),
        ),
        "The photo is kept in the note both ways.",
    ),
    TutorialPage(
        "Calendar, reminders, alarms",
        "Mention a day or time, and it goes in your note and in the calendar \"Notes Chat\". Your calendar app alerts you.",
        listOf(
            Example("Dentist on Tuesday at 4", "An event, with an alert before"),
            Example("Remind me tomorrow at 11 to call the bank", "A reminder at 11"),
            Example("Remind me every Tuesday and Thursday at 6 pm to water the plants", "A reminder that repeats"),
            Example("What's on this week?", "Looks in your calendar"),
            Example("Wake me at 6 am", "An alarm in your Clock app, after you tap Set alarm"),
        ),
        "The calendar \"Notes Chat\" must be open in your calendar app. The app helps you with that.",
    ),
    TutorialPage(
        "Make it yours",
        "Teach the app your rules, and keep your notes tidy.",
        listOf(
            Example("From now on, put all my todos in one note", "A rule for every later message"),
            Example("Consolidate all my notes", "Suggests which notes to join, and waits for you"),
        ),
        "You can read and edit your rules in Settings under Instructions.",
    ),
    TutorialPage(
        "Your notes stay yours",
        "The AI runs on this phone, and your notes are not sent to any AI service. Nothing is changed or deleted without your yes.",
        listOf(
            Example("Obsidian vault", "Keeps your notes as files that Obsidian opens", tap = true),
            Example("Backup and Restore", "Takes your rules and settings to a new phone", tap = true),
        ),
        "Both are in Settings. This tutorial is in the menu. If the app has no model yet, it downloads one next: 3.7 GB, only once.",
    ),
)

/** Shown when the app is opened for the first time, and from the menu. */
@Composable
internal fun TutorialScreen(onClose: () -> Unit) {
    val pager = rememberPagerState { TUTORIAL.size }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == TUTORIAL.lastIndex
    fun go(to: Int) {
        scope.launch { pager.animateScrollToPage(to) }
    }
    BackHandler { if (pager.currentPage > 0) go(pager.currentPage - 1) else onClose() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("How to use Notes Chat", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onClose) { Text(if (last) "Close" else "Skip") }
            }
            HorizontalPager(pager, Modifier.weight(1f).widthIn(max = 600.dp)) { Page(TUTORIAL[it]) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clearAndSetSemantics { contentDescription = "Page ${pager.currentPage + 1} of ${TUTORIAL.size}" },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TUTORIAL.indices.forEach {
                        Box(Modifier.size(8.dp).background(if (it == pager.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape))
                    }
                }
                if (pager.currentPage > 0) TextButton(onClick = { go(pager.currentPage - 1) }) { Text("Back") }
                Button(onClick = { if (last) onClose() else go(pager.currentPage + 1) }) { Text(if (last) "Start" else "Next") }
            }
        }
    }
}

@Composable
private fun Page(page: TutorialPage) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
        Text(page.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Text(page.text, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(24.dp))
        page.examples.forEach { example ->
            Column(Modifier.fillMaxWidth().padding(bottom = 20.dp).semantics(mergeDescendants = true) {}) {
                // What is said looks like a message in the chat, and what is tapped looks like a button.
                if (example.tap) Surface(shape = CircleShape, color = colors.surfaceContainerHighest) {
                    Text(example.say, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), fontWeight = FontWeight.Medium)
                } else Surface(Modifier.align(Alignment.End), shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
                    Text(example.say, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                }
                Text(example.happens, Modifier.padding(top = 6.dp, start = if (example.tap) 16.dp else 0.dp), color = colors.tertiary, fontWeight = FontWeight.Medium)
            }
        }
        page.note?.let { Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
    }
}
