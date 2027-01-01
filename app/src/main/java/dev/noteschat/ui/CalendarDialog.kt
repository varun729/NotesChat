package dev.noteschat.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.noteschat.CalendarState
import dev.noteschat.ChatController
import dev.noteschat.core.Entry
import dev.noteschat.data.PhoneCalendar
import dev.noteschat.llm.LocalModel

/** Connects the phone's calendar: first the permission, then the calendar that the user has made. */
@Composable
internal fun CalendarDialog(controller: ChatController, onClose: () -> Unit) {
    val state by controller.calendar.collectAsState()
    val which by controller.which.collectAsState()
    val context = LocalContext.current
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        refused = result.values.any { !it }
        controller.useCalendar(true)
    }
    LaunchedEffect(Unit) { controller.checkCalendar() }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Calendar and reminders") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (val s = state) {
                    CalendarState.Off, CalendarState.NotAllowed -> {
                        Text("Notes Chat puts events and reminders in a calendar named \"${Entry.NAME}\", and your calendar app alerts you.")
                        Text("1. Open \"${Entry.NAME}\" in your calendar app: switch it on in the list of calendars there.")
                        OutlinedButton(onClick = { openCalendarApp(context) }) { Text("Open calendar app") }
                        Text("2. Come back and allow Notes Chat to use the calendar.")
                        if (refused) {
                            Text("Android did not give the permission. You can allow Calendar in the app's settings.", color = MaterialTheme.colorScheme.error)
                            OutlinedButton(onClick = {
                                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                            }) { Text("Open settings") }
                        }
                        Button(onClick = { ask.launch(PhoneCalendar.PERMISSIONS.toTypedArray()) }) { Text("Connect") }
                        Text(
                            "The app looks at the calendars that are switched on there, and adds only to \"${Entry.NAME}\". If that one is in a Google account, Google gets the title, time and place of each entry, and nothing else from your notes.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    CalendarState.Missing -> {
                        Text("The calendar \"${Entry.NAME}\" is not open on this phone yet.", fontWeight = FontWeight.SemiBold)
                        Text("Open your calendar app and switch on \"${Entry.NAME}\" under your Google account. Syncing can take a few minutes.")
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = { openCalendarApp(context) }) { Text("Open calendar app") }
                            OutlinedButton(onClick = controller::lookForCalendar) { Text("Look again") }
                        }
                        Text("Is it not in the list? Then create it once: open calendar.google.com in a browser (on a phone, as desktop page). Next to \"Other calendars\", choose +, then \"Create new calendar\", and name it ${Entry.NAME}.", style = MaterialTheme.typography.bodySmall)
                    }
                    is CalendarState.Ready -> {
                        if (s.shown) Text("Connected to ${Entry.NAME}${if (s.account.isEmpty()) "" else " in ${s.account}"}.") else {
                            Text("The calendar \"${Entry.NAME}\" is switched off in your calendar app, so nothing goes in it. Please switch it on there.", fontWeight = FontWeight.SemiBold)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = { openCalendarApp(context) }) { Text("Open calendar app") }
                                OutlinedButton(onClick = controller::lookForCalendar) { Text("Look again") }
                            }
                        }
                        if (which != LocalModel.GEMMA) Text("${which.title} can't use the calendar. Choose ${LocalModel.GEMMA.title} under Model.", color = MaterialTheme.colorScheme.error)
                        if (s.shown) Text("Try \"dentist on Tuesday at 4\", \"remind me tomorrow at 11 to call the bank\" or \"what's on this week?\"")
                    }
                }
                if (state == CalendarState.Off) TextButton(onClick = {
                    controller.useCalendar(false)
                    onClose()
                }, contentPadding = PaddingValues(0.dp)) { Text("Don't use a calendar") }
                if (state != CalendarState.Off) TextButton(onClick = { controller.useCalendar(false) }, contentPadding = PaddingValues(0.dp)) {
                    Text("Disconnect")
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/** Mentions the calendar once. */
@Composable
internal fun CalendarLine(controller: ChatController) {
    val state by controller.calendar.collectAsState()
    val offer by controller.offerCalendar.collectAsState()
    var show by remember { mutableStateOf(false) }
    if (show) CalendarDialog(controller) { show = false }
    val text = when {
        state == CalendarState.Missing -> "The calendar ${Entry.NAME} is not on this phone, so nothing goes in the calendar."
        (state as? CalendarState.Ready)?.shown == false -> "The calendar ${Entry.NAME} is switched off in your calendar app, so nothing goes in it."
        state == CalendarState.NotAllowed -> "The calendar permission is off, so nothing goes in the calendar."
        state == CalendarState.Off && offer -> "Notes Chat can put events and reminders in your calendar."
        else -> return
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { show = true }) { Text("Set up") }
        if (state == CalendarState.Off) TextButton(onClick = controller::declineCalendar) { Text("Not now") }
    }
}
