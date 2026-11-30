package org.openplayer.ui.mobile

import androidx.compose.ui.graphics.ImageBitmap

expect fun decodeByteArrayToImageBitmap(bytes: ByteArray): ImageBitmap?

expect suspend fun fetchArtworkBytes(url: String): ByteArray?
