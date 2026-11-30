package org.openplayer.ui.mobile

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

actual fun decodeByteArrayToImageBitmap(bytes: ByteArray): ImageBitmap? {
    return runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}

actual suspend fun fetchArtworkBytes(url: String): ByteArray? = withContext(Dispatchers.IO) {
    runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.doInput = true
        conn.connect()
        if (conn.responseCode in 200..299) {
            conn.inputStream.use { it.readBytes() }
        } else {
            null
        }
    }.onFailure {
        val redactedUrl = url.substringBefore('?')
        android.util.Log.w("AsyncArtworkImage", "Failed to fetch artwork from $redactedUrl")
    }.getOrNull()
}
