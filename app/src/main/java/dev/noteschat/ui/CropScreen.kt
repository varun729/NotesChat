package dev.noteschat.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.noteschat.core.CropBox

/** Lets the user choose the part of a photo to read and keep. */
@Composable
internal fun CropScreen(photo: Bitmap, fromCamera: Boolean, onTurn: () -> Unit, onUse: (CropBox) -> Unit, onCancel: () -> Unit) {
    var box by remember(photo) { mutableStateOf(CropBox()) }
    var askDiscard by remember { mutableStateOf(false) }
    // A photo from the gallery is still there afterwards, but one just taken is not.
    val leave = { if (fromCamera) askDiscard = true else onCancel() }
    BackHandler(onBack = leave)
    if (askDiscard) AlertDialog(
        onDismissRequest = { askDiscard = false },
        title = { Text("Discard this photo?") },
        text = { Text("It is not in your gallery.") },
        confirmButton = { TextButton(onClick = onCancel) { Text("Discard", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("Keep") } },
    )
    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Column(Modifier.safeDrawingPadding().fillMaxSize()) {
            Text("Drag the corners to the text that you want", Modifier.fillMaxWidth().padding(16.dp), style = MaterialTheme.typography.bodyLarge)
            Box(Modifier.weight(1f).fillMaxWidth()) { Photo(photo, box) { box = it } }
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = leave) { Text("Cancel", color = Color.White) }
                TextButton(onClick = onTurn) { Text("Turn", color = Color.White) }
                Button(onClick = { onUse(box) }) { Text("Read text") }
            }
        }
    }
}

@Composable
private fun Photo(photo: Bitmap, box: CropBox, onBox: (CropBox) -> Unit) {
    val image = remember(photo) { photo.asImageBitmap() }
    val now by androidx.compose.runtime.rememberUpdatedState(box)
    Canvas(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp).semantics { contentDescription = "Photo to crop" }.pointerInput(photo) {
            var hold: CropBox.Hold? = null
            detectDragGestures(
                onDragStart = { at ->
                    val frame = frame(photo, size.width.toFloat(), size.height.toFloat())
                    val reach = 36.dp.toPx()
                    hold = now.hold((at.x - frame.left) / frame.width, (at.y - frame.top) / frame.height, reach / frame.width, reach / frame.height)
                },
            ) { change, by ->
                change.consume()
                val frame = frame(photo, size.width.toFloat(), size.height.toFloat())
                hold?.let { onBox(now.drag(it, by.x / frame.width, by.y / frame.height)) }
            }
        },
    ) {
        val frame = frame(photo, size.width, size.height)
        drawImage(image, dstOffset = IntOffset(frame.left.toInt(), frame.top.toInt()), dstSize = IntSize(frame.width.toInt(), frame.height.toInt()))
        val part = Rect(frame.left + box.left * frame.width, frame.top + box.top * frame.height, frame.left + box.right * frame.width, frame.top + box.bottom * frame.height)
        val dim = Color.Black.copy(alpha = 0.6f)
        drawRect(dim, Offset(frame.left, frame.top), Size(frame.width, part.top - frame.top))
        drawRect(dim, Offset(frame.left, part.bottom), Size(frame.width, frame.bottom - part.bottom))
        drawRect(dim, Offset(frame.left, part.top), Size(part.left - frame.left, part.height))
        drawRect(dim, Offset(part.right, part.top), Size(frame.right - part.right, part.height))
        drawRect(Color.White, part.topLeft, part.size, style = Stroke(2.dp.toPx()))
        for (corner in listOf(part.topLeft, part.topRight, part.bottomLeft, part.bottomRight)) drawCircle(Color.White, 9.dp.toPx(), corner)
    }
}

/** Where the whole photo is drawn. */
private fun frame(photo: Bitmap, width: Float, height: Float): Rect {
    val scale = minOf(width / photo.width, height / photo.height)
    val size = Size(photo.width * scale, photo.height * scale)
    return Rect(Offset((width - size.width) / 2, (height - size.height) / 2), size)
}
