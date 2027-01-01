package dev.noteschat.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.noteschat.core.CropBox
import dev.noteschat.core.PenStroke
import kotlinx.coroutines.CancellationException

/** Two steps: the user chooses the part of a photo to keep, and can then draw on that part. [hasPen] only changes the words. [onUse] also gets whether to read the text. */
@Composable
internal fun CropScreen(
    photo: Bitmap,
    fromCamera: Boolean,
    hasPen: Boolean,
    drawn: List<PenStroke>,
    onDraw: (PenStroke) -> Unit,
    onUndo: () -> Unit,
    onTurn: () -> Unit,
    onUse: (CropBox, Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    var box by remember(photo) { mutableStateOf(CropBox()) }
    var drawing by remember(photo) { mutableStateOf(false) }
    var color by rememberSaveable { mutableStateOf(PenStroke.Color.RED) }
    var askDiscard by remember { mutableStateOf(false) }
    // A photo from the gallery is still there afterwards, but one just taken is not.
    val leave = { if (fromCamera || drawn.isNotEmpty()) askDiscard = true else onCancel() }
    BackHandler { if (drawing) drawing = false else leave() }
    if (askDiscard) AlertDialog(
        onDismissRequest = { askDiscard = false },
        title = { Text(if (fromCamera) "Discard this photo?" else "Discard your drawing?") },
        text = { Text(if (fromCamera) "It is not in your gallery." else "The photo itself stays in your gallery.") },
        confirmButton = { TextButton(onClick = onCancel) { Text("Discard", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("Keep") } },
    )
    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Column(Modifier.safeDrawingPadding().fillMaxSize()) {
            Text(
                if (drawing) "Draw with ${if (hasPen) "the S Pen or a finger" else "your finger"}, if you like" else "Drag the corners to the part that you want",
                Modifier.fillMaxWidth().padding(16.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
            Box(Modifier.weight(1f).fillMaxWidth()) { if (drawing) Drawing(photo, box, drawn, color, onDraw) else Crop(photo, box, drawn) { box = it } }
            if (drawing) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                for (one in PenStroke.Color.entries) PenColor(one, one == color) { color = one }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onUndo, enabled = drawn.isNotEmpty(), colors = ButtonDefaults.textButtonColors(contentColor = Color.White, disabledContentColor = Color.Gray)) { Text("Undo") }
            }
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                if (drawing) {
                    TextButton(onClick = { drawing = false }) { Text("Back", color = Color.White) }
                    TextButton(onClick = { onUse(box, false) }) { Text("Photo note", color = Color.White) }
                    Button(onClick = { onUse(box, true) }) { Text("Read text") }
                } else {
                    TextButton(onClick = leave) { Text("Cancel", color = Color.White) }
                    TextButton(onClick = onTurn) { Text("Turn", color = Color.White) }
                    Button(onClick = { drawing = true }) { Text("Next") }
                }
            }
        }
    }
}

@Composable
private fun PenColor(color: PenStroke.Color, chosen: Boolean, onChoose: () -> Unit) {
    Box(
        Modifier.size(48.dp).selectable(chosen, role = Role.RadioButton, onClick = onChoose).semantics { contentDescription = color.title },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(36.dp)) {
            drawCircle(Color(color.argb), 11.dp.toPx())
            if (chosen) drawCircle(Color.White, 16.dp.toPx(), style = Stroke(2.dp.toPx()))
        }
    }
}

/** For how long after the pen was last seen a touch is taken for the hand that holds it. */
private const val PEN_MILLIS = 5_000L

/**
 * Calls back with each line that is drawn, by a pen or a finger. The pen comes first: while it touches the screen or
 * hovers over it, and shortly after, fingers and a resting hand do nothing. A line that such a hand has begun before
 * the pen was near is dropped, with [onCancel].
 */
private suspend fun PointerInputScope.detectLines(onMove: (List<Offset>) -> Unit, onEnd: () -> Unit, onCancel: () -> Unit) = awaitPointerEventScope {
    var penSeen: Long? = null
    fun PointerInputChange.isPen() = type == PointerType.Stylus || type == PointerType.Eraser
    fun PointerEvent.noted() = also { event -> event.changes.lastOrNull { it.isPen() }?.let { penSeen = it.uptimeMillis } }
    var event = awaitPointerEvent(PointerEventPass.Initial).noted()
    while (true) {
        val downs = event.changes.filter { it.changedToDown() }
        val down = downs.firstOrNull { it.isPen() } ?: downs.firstOrNull { touch -> penSeen.let { it == null || touch.uptimeMillis - it > PEN_MILLIS } }
        if (down == null) {
            event = awaitPointerEvent(PointerEventPass.Initial).noted()
            continue
        }
        down.consume()
        onMove(listOf(down.position))
        try {
            while (true) {
                event = awaitPointerEvent(PointerEventPass.Initial).noted()
                val change = event.changes.firstOrNull { it.id == down.id }
                // Android also takes a touch back when the pen comes, and then the change is consumed already.
                if (!down.isPen() && (event.changes.any { it.isPen() } || change != null && !change.pressed && change.isConsumed)) {
                    onCancel()
                    break // The same event can be the start of a line by the pen.
                }
                if (change != null && change.pressed) onMove(change.historical.map { it.position } + change.position)
                change?.consume()
                if (change == null || !change.pressed) {
                    onEnd()
                    event = awaitPointerEvent(PointerEventPass.Initial).noted()
                    break
                }
            }
        } catch (e: CancellationException) {
            onCancel()
            throw e
        }
    }
}

private val AREA = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp)

/** The whole photo, with the box that fingers move. */
@Composable
private fun Crop(photo: Bitmap, box: CropBox, drawn: List<PenStroke>, onBox: (CropBox) -> Unit) {
    val image = remember(photo) { photo.asImageBitmap() }
    val now by rememberUpdatedState(box)
    Canvas(
        AREA.semantics { contentDescription = "Photo to crop" }.pointerInput(photo) {
            var hold: CropBox.Hold? = null
            detectDragGestures(
                onDragStart = { at ->
                    val frame = frame(photo.width, photo.height, size.width.toFloat(), size.height.toFloat())
                    val reach = 36.dp.toPx()
                    hold = now.hold((at.x - frame.left) / frame.width, (at.y - frame.top) / frame.height, reach / frame.width, reach / frame.height)
                },
            ) { change, by ->
                change.consume()
                val frame = frame(photo.width, photo.height, size.width.toFloat(), size.height.toFloat())
                hold?.let { onBox(now.drag(it, by.x / frame.width, by.y / frame.height)) }
            }
        },
    ) {
        val frame = frame(photo.width, photo.height, size.width, size.height)
        drawImage(image, dstOffset = IntOffset(frame.left.toInt(), frame.top.toInt()), dstSize = IntSize(frame.width.toInt(), frame.height.toInt()))
        val part = Rect(frame.left + box.left * frame.width, frame.top + box.top * frame.height, frame.left + box.right * frame.width, frame.top + box.bottom * frame.height)
        clipRect(part.left, part.top, part.right, part.bottom) { drawn.forEach { draw(it.within(box), part) } }
        val dim = Color.Black.copy(alpha = 0.6f)
        drawRect(dim, Offset(frame.left, frame.top), Size(frame.width, part.top - frame.top))
        drawRect(dim, Offset(frame.left, part.bottom), Size(frame.width, frame.bottom - part.bottom))
        drawRect(dim, Offset(frame.left, part.top), Size(part.left - frame.left, part.height))
        drawRect(dim, Offset(part.right, part.top), Size(frame.right - part.right, part.height))
        drawRect(Color.White, part.topLeft, part.size, style = Stroke(2.dp.toPx()))
        for (corner in listOf(part.topLeft, part.topRight, part.bottomLeft, part.bottomRight)) drawCircle(Color.White, 9.dp.toPx(), corner)
    }
}

/** Only the chosen part, as large as it fits, for drawing. */
@Composable
private fun Drawing(photo: Bitmap, box: CropBox, drawn: List<PenStroke>, color: PenStroke.Color, onDraw: (PenStroke) -> Unit) {
    val image = remember(photo) { photo.asImageBitmap() }
    val (x, y, w, h) = remember(photo, box) { box.pixels(photo.width, photo.height) }
    val pen by rememberUpdatedState(color)
    val send by rememberUpdatedState(onDraw)
    var line by remember(photo) { mutableStateOf(emptyList<PenStroke.Point>()) }
    Canvas(
        AREA.semantics { contentDescription = "Photo to draw on" }.pointerInput(photo, box) {
            detectLines(
                onMove = { points ->
                    val frame = frame(w, h, size.width.toFloat(), size.height.toFloat())
                    line = line + points.map { PenStroke.point((it.x - frame.left) / frame.width, (it.y - frame.top) / frame.height) }
                },
                onEnd = {
                    if (line.isNotEmpty()) send(PenStroke(pen, line).outOf(box))
                    line = emptyList()
                },
                onCancel = { line = emptyList() },
            )
        },
    ) {
        val frame = frame(w, h, size.width, size.height)
        drawImage(image, IntOffset(x, y), IntSize(w, h), IntOffset(frame.left.toInt(), frame.top.toInt()), IntSize(frame.width.toInt(), frame.height.toInt()))
        clipRect(frame.left, frame.top, frame.right, frame.bottom) { (drawn.map { it.within(box) } + PenStroke(color, line)).forEach { draw(it, frame) } }
    }
}

/** Draws a line whose points are fractions of this [part] of the screen. */
private fun DrawScope.draw(stroke: PenStroke, part: Rect) {
    val path = Path()
    stroke.points.forEachIndexed { i, p ->
        val x = part.left + p.x * part.width
        val y = part.top + p.y * part.height
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    // A mere tap is a dot.
    stroke.points.singleOrNull()?.let { path.lineTo(part.left + it.x * part.width + 0.1f, part.top + it.y * part.height) }
    drawPath(path, Color(stroke.color.argb), style = Stroke(PenStroke.WIDTH * maxOf(part.width, part.height), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Where a picture of this size is drawn. */
private fun frame(pictureWidth: Int, pictureHeight: Int, width: Float, height: Float): Rect {
    val scale = minOf(width / pictureWidth, height / pictureHeight)
    val size = Size(pictureWidth * scale, pictureHeight * scale)
    return Rect(Offset((width - size.width) / 2, (height - size.height) / 2), size)
}
