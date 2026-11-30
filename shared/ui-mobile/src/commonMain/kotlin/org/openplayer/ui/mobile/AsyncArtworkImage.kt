package org.openplayer.ui.mobile

import androidx.compose.foundation.Image
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale

private val artworkMemoryCache = mutableMapOf<String, ImageBitmap>()

@Composable
fun AsyncArtworkImage(
    artworkUrl: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholder: @Composable () -> Unit
) {
    if (artworkUrl.isNullOrBlank()) {
        placeholder()
        return
    }

    var imageBitmap by remember(artworkUrl) { mutableStateOf(artworkMemoryCache[artworkUrl]) }

    LaunchedEffect(artworkUrl) {
        if (imageBitmap == null) {
            val bytes = fetchArtworkBytes(artworkUrl)
            if (bytes != null) {
                val decoded = decodeByteArrayToImageBitmap(bytes)
                if (decoded != null) {
                    artworkMemoryCache[artworkUrl] = decoded
                    imageBitmap = decoded
                }
            }
        }
    }

    val currentBitmap = imageBitmap
    if (currentBitmap != null) {
        Image(
            bitmap = currentBitmap,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier
        )
    } else {
        placeholder()
    }
}
