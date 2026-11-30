package org.openplayer.ui.mobile

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Image
import kotlinx.cinterop.*
import platform.Foundation.*

actual fun decodeByteArrayToImageBitmap(bytes: ByteArray): ImageBitmap? {
    return runCatching {
        org.jetbrains.skia.Bitmap.makeFromImage(Image.makeFromEncoded(bytes)).asComposeImageBitmap()
    }.getOrNull()
}

@OptIn(ExperimentalForeignApi::class)
actual suspend fun fetchArtworkBytes(url: String): ByteArray? = runCatching {
    val nsUrl = NSURL.URLWithString(url) ?: return null
    val data = NSData.dataWithContentsOfURL(nsUrl) ?: return null
    val length = data.length.toInt()
    if (length == 0) return null
    val byteArray = ByteArray(length)
    byteArray.usePinned { pinned ->
        platform.posix.memcpy(pinned.addressOf(0), data.bytes, data.length)
    }
    byteArray
}.getOrNull()
