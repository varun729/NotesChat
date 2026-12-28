package dev.noteschat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.noteschat.R
import dev.noteschat.core.Recordings
import dev.noteschat.llm.Player
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class RecordingAccess(val player: Player, val find: (String) -> File?)

/** Lets any screen play the recordings linked in a note. */
internal val LocalRecordings = staticCompositionLocalOf<RecordingAccess?> { null }

/** A recording or photo named in a note. */
@Composable
internal fun LinkedRecording(name: String, color: Color = Color.Unspecified) {
    if (Recordings.isPhoto(name)) return LinkedPhoto(name)
    val access = LocalRecordings.current
    val file by produceState<File?>(null, name, access) {
        value = withContext(Dispatchers.IO) { access?.find(name) }
    }
    val sound = file
    if (sound == null || access == null) Text("Recording not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
    else PlayButton(sound, access.player, color)
}

@Composable
internal fun PlayButton(sound: File, player: Player, color: Color = Color.Unspecified, modifier: Modifier = Modifier) {
    val playing by player.playing.collectAsState()
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilledTonalIconButton(onClick = { player.toggle(sound) }) {
            if (playing == sound) Icon(painterResource(R.drawable.ic_stop), contentDescription = "Stop playing")
            else Icon(painterResource(R.drawable.ic_play), contentDescription = "Play recording")
        }
        Text("Recording  ${clock(Recordings.seconds(sound))}", color = color)
    }
}

internal fun clock(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)
