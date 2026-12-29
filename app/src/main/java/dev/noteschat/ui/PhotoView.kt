package dev.noteschat.ui

import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.noteschat.core.Log
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A photo named in a note. */
@Composable
internal fun LinkedPhoto(name: String) {
    val access = LocalRecordings.current
    val file by produceState<File?>(null, name, access) {
        value = withContext(Dispatchers.IO) { access?.find(name) }
    }
    val photo = file
    if (photo == null) Text("Photo not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
    else PhotoView(photo, Modifier.padding(vertical = 4.dp).heightIn(max = 240.dp))
}

/** Tap it to see it in full. */
@Composable
internal fun PhotoView(photo: File, modifier: Modifier = Modifier) {
    var open by remember(photo) { mutableStateOf(false) }
    val image by picture(photo, 900)
    image?.let {
        Image(it, contentDescription = "Photo", modifier.clip(RoundedCornerShape(12.dp)).clickable { open = true }, contentScale = ContentScale.Fit)
    }
    if (open) Dialog(onDismissRequest = { open = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        val full by picture(photo, 2000)
        Surface(Modifier.fillMaxSize().clickable { open = false }) {
            full?.let { Image(it, contentDescription = "Photo in full", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
    }
}

@Composable
private fun picture(photo: File, longest: Int) = produceState<ImageBitmap?>(null, photo, longest) {
    value = withContext(Dispatchers.IO) {
        try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(photo.readBytes()))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE // The screen is drawn without the GPU.
                val scale = longest.toFloat() / maxOf(info.size.width, info.size.height)
                if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            }.asImageBitmap()
        } catch (e: Exception) {
            Log.w("PhotoView", "${photo.name} can't be shown", e)
            null
        }
    }
}
