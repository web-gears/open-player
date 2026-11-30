package org.openplayer.ui.mobile

import androidx.compose.ui.graphics.ImageBitmap

expect fun generateQrCodeBitmap(content: String, sizePx: Int = 512): ImageBitmap?
