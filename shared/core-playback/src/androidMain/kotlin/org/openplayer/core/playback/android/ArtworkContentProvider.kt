package org.openplayer.core.playback.android

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import org.openplayer.core.database.AndroidCatalogStorage
import org.openplayer.core.database.ServerConfigRepository
import org.openplayer.core.model.ServerType
import org.openplayer.core.provider.ServerConnectionConfig
import org.openplayer.core.provider.jellyfin.JellyfinMusicProvider
import org.openplayer.core.provider.navidrome.NavidromeMusicProvider
import org.openplayer.core.provider.resolveProvider
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Android ContentProvider serving remote album and track artwork to the car's native
 * OEM media center (Android Automotive OS) and Android Auto.
 *
 * In accordance with Google's Android for Cars "Display Media Artwork" guidelines,
 * automotive head units do not fetch remote http/https artwork directly from MediaMetadata
 * due to system process sandboxing. Instead, artwork must be served as local content:// URIs.
 *
 * Also provides on-the-fly rendering and disk caching for curated automotive icons,
 * decade badges, and sleek fallback covers when remote servers return 404 or are offline.
 */
class ArtworkContentProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") {
            throw SecurityException("ArtworkContentProvider is read-only")
        }
        val rawId = uri.lastPathSegment?.takeIf { isValidArtworkId(it) } ?: return null
        val ctx = context ?: return null
        if (ServerConfigRepository.shared.activeConfig.value == null) {
            AndroidCatalogStorage.setup(ctx)
        }
        val isFavBadged = isFavoriteBadgedArtworkId(rawId)
        val baseArtworkId = stripFavoriteBadgePrefix(rawId)
        val (baseFile, isFallback) = resolveBaseArtworkFile(ctx, baseArtworkId) ?: return null
        if (!isFavBadged) {
            return ParcelFileDescriptor.open(baseFile, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val targetFile = if (isFallback) {
            getFallbackArtworkFile(ctx, rawId)
        } else {
            getCachedArtworkFile(ctx, rawId)
        }
        withArtworkLock(rawId) {
            if (!targetFile.exists() ||
                targetFile.length() == 0L ||
                !hasValidImageHeader(targetFile) ||
                targetFile.lastModified() < baseFile.lastModified()
            ) {
                if (targetFile.exists()) {
                    targetFile.delete()
                }
                createFavoriteBadgedArtwork(baseFile, targetFile)
            }
        }
        val fileToServe = if (targetFile.exists() && targetFile.length() > 0L && hasValidImageHeader(targetFile)) {
            targetFile
        } else {
            baseFile
        }
        return ParcelFileDescriptor.open(fileToServe, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun resolveBaseArtworkFile(ctx: Context, artworkId: String): Pair<File, Boolean>? {
        val cacheFile = getCachedArtworkFile(ctx, artworkId)
        val result: Pair<File, Boolean> = withArtworkLock(artworkId) {
            if (isSpecialIconId(artworkId)) {
                if (!cacheFile.exists() || cacheFile.length() == 0L || !hasValidImageHeader(cacheFile)) {
                    cacheFile.delete()
                    generateIconOrFallback(artworkId, cacheFile)
                }
                cacheFile to false
            } else if (!cacheFile.exists() || cacheFile.length() == 0L || !hasValidImageHeader(cacheFile)) {
                if (cacheFile.exists()) {
                    cacheFile.delete()
                }
                val config = ServerConfigRepository.shared.activeConfig.value
                val downloaded = if (config != null) {
                    val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
                    val url = provider.buildArtworkUrl(config, artworkId, maxWidthPx = 600)
                    copyOrDownloadArtworkToCache(ctx, url, cacheFile)
                } else {
                    false
                }

                if (downloaded && cacheFile.exists() && cacheFile.length() > 0L && hasValidImageHeader(cacheFile)) {
                    cacheFile to false
                } else {
                    if (cacheFile.exists()) {
                        cacheFile.delete()
                    }
                    // If remote artwork doesn't exist on server (404) or car is offline,
                    // serve an ephemeral fallback file rather than poisoning the permanent cache file.
                    val fallbackFile = getFallbackArtworkFile(ctx, artworkId)
                    if (!fallbackFile.exists() || fallbackFile.length() == 0L || !hasValidImageHeader(fallbackFile)) {
                        fallbackFile.delete()
                        generateIconOrFallback(artworkId, fallbackFile)
                    }
                    fallbackFile to true
                }
            } else {
                cacheFile to false
            }
        }
        val fileToServe = result.first
        return if (fileToServe.exists() && fileToServe.length() > 0L) result else null
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String = "image/png"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val TAG = "ArtworkContentProvider"
        private const val MAX_ARTWORK_BYTES = 10L * 1024L * 1024L
        const val FAVORITE_BADGE_PREFIX = "favbadge_"
        private val ARTWORK_ID_REGEX = Regex("^[a-zA-Z0-9._-]+$")
        private val jellyfinProvider = JellyfinMusicProvider()
        private val navidromeProvider = NavidromeMusicProvider()
        private val artworkLocks = ConcurrentHashMap<String, Any>()

        fun toFavoriteBadgedArtworkId(artworkId: String): String =
            if (artworkId.startsWith(FAVORITE_BADGE_PREFIX)) artworkId else "$FAVORITE_BADGE_PREFIX$artworkId"

        internal fun isFavoriteBadgedArtworkId(id: String?): Boolean =
            id != null && id.startsWith(FAVORITE_BADGE_PREFIX) && id.length > FAVORITE_BADGE_PREFIX.length

        internal fun stripFavoriteBadgePrefix(id: String): String =
            if (isFavoriteBadgedArtworkId(id)) id.removePrefix(FAVORITE_BADGE_PREFIX) else id

        internal fun isValidArtworkId(id: String?): Boolean {
            val baseId = when {
                id == null -> return false
                isFavoriteBadgedArtworkId(id) -> {
                    val stripped = id.removePrefix(FAVORITE_BADGE_PREFIX)
                    if (stripped.startsWith(FAVORITE_BADGE_PREFIX)) return false
                    stripped
                }
                else -> id
            }
            if (baseId.isBlank() || baseId.length > 128) return false
            if (baseId.contains("..")) return false
            return ARTWORK_ID_REGEX.matches(baseId)
        }

        internal fun calculateSampleSize(width: Int, height: Int, maxDimPx: Int = 1024): Int {
            if (width <= 0 || height <= 0 || maxDimPx <= 0) return 1
            var sampleSize = 1
            while ((width / sampleSize) > maxDimPx || (height / sampleSize) > maxDimPx) {
                sampleSize *= 2
            }
            return sampleSize
        }

        internal fun isSafeRedirectTarget(originUrl: String, redirectUrl: String): Boolean {
            return runCatching {
                val origin = URL(originUrl)
                val target = URL(redirectUrl)
                val originScheme = origin.protocol.lowercase()
                val targetScheme = target.protocol.lowercase()
                if (targetScheme != "http" && targetScheme != "https") return@runCatching false
                if (originScheme == "https" && targetScheme != "https") return@runCatching false
                val originHost = origin.host?.lowercase().orEmpty()
                val targetHost = target.host?.lowercase().orEmpty()
                originHost.isNotBlank() && originHost == targetHost
            }.getOrDefault(false)
        }

        private inline fun <T> withArtworkLock(artworkId: String, block: () -> T): T {
            val lock = artworkLocks.computeIfAbsent(artworkId) { Any() }
            return synchronized(lock, block)
        }

        internal fun createUniqueTempFile(destinationFile: File): File =
            File(
                destinationFile.parentFile,
                "${destinationFile.name}.${Thread.currentThread().id}.${System.nanoTime()}.tmp"
            )

        internal fun hasValidImageHeader(file: File): Boolean {
            if (!file.exists() || file.length() < 2L) return false
            return runCatching {
                val header = ByteArray(12)
                val read = file.inputStream().use { it.read(header) }
                hasValidImageHeaderBytes(header, read)
            }.getOrDefault(false)
        }

        internal fun hasValidImageHeaderBytes(header: ByteArray, length: Int = header.size): Boolean {
            if (length < 2) return false
            val b0 = header[0].toInt() and 0xFF
            val b1 = header[1].toInt() and 0xFF
            // PNG: 89 50 4E 47
            if (length >= 8 && b0 == 0x89 && b1 == 0x50 &&
                (header[2].toInt() and 0xFF) == 0x4E &&
                (header[3].toInt() and 0xFF) == 0x47
            ) return true
            // JPEG: FF D8 FF
            if (length >= 3 && b0 == 0xFF && b1 == 0xD8 && (header[2].toInt() and 0xFF) == 0xFF) return true
            // WebP: RIFF....WEBP
            if (length >= 12 &&
                b0 == 'R'.code && b1 == 'I'.code &&
                header[2].toInt() == 'F'.code && header[3].toInt() == 'F'.code &&
                header[8].toInt() == 'W'.code && header[9].toInt() == 'E'.code &&
                header[10].toInt() == 'B'.code && header[11].toInt() == 'P'.code
            ) return true
            // GIF: GIF8
            if (length >= 6 &&
                b0 == 'G'.code && b1 == 'I'.code &&
                header[2].toInt() == 'F'.code && header[3].toInt() == '8'.code
            ) return true
            // BMP: BM
            if (b0 == 'B'.code && b1 == 'M'.code) return true
            return false
        }

        fun isSpecialIconId(id: String): Boolean =
            id.startsWith("icon_") || id.startsWith("badge_")

        /**
         * Builds a content:// URI pointing to this ContentProvider for a given artwork item.
         */
        fun getArtworkContentUri(context: Context, artworkId: String?): Uri? {
            if (artworkId.isNullOrBlank()) return null
            val authority = "${context.packageName}.artwork"
            return Uri.parse("content://$authority/$artworkId")
        }

        /**
         * Resolves the disk cache destination for an artwork ID.
         */
        fun getCachedArtworkFile(context: Context, artworkId: String): File =
            getCachedArtworkFile(File(context.cacheDir, "artwork_cache"), artworkId)

        internal fun getCachedArtworkFile(cacheDir: File, artworkId: String): File {
            cacheDir.mkdirs()
            val safeName = artworkId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            return File(cacheDir, "art_$safeName.png")
        }

        /**
         * Resolves an ephemeral fallback file path so failed remote downloads never poison the main cache.
         */
        internal fun getFallbackArtworkFile(context: Context, artworkId: String): File =
            getFallbackArtworkFile(File(context.cacheDir, "artwork_cache"), artworkId)

        internal fun getFallbackArtworkFile(cacheDir: File, artworkId: String): File {
            cacheDir.mkdirs()
            val safeName = artworkId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            return File(cacheDir, "fallback_$safeName.png")
        }

        /**
         * Generates on-the-fly modern vector graphics and decade badges for car media items.
         */
        fun generateIconOrFallback(artworkId: String, destinationFile: File): Boolean {
            val size = 512
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)

            when {
                artworkId == "icon_full_shuffle" -> drawFullShuffleIcon(canvas, size)
                artworkId == "icon_repeat_all" -> drawRepeatAllIcon(canvas, size)
                artworkId == "icon_favorites_shuffle" -> drawFavoritesIcon(canvas, size)
                artworkId == "icon_party_jam" -> drawPartyJamIcon(canvas, size)
                artworkId == "icon_genre_shuffle" -> drawGenreShuffleIcon(canvas, size)
                artworkId == "icon_decade_shuffle" -> drawDecadeShuffleIcon(canvas, size)
                artworkId.startsWith("badge_decade_") -> {
                    val decade = artworkId.removePrefix("badge_decade_").toIntOrNull() ?: 2020
                    drawDecadeBadge(canvas, size, decade)
                }
                artworkId == "icon_playlists" -> drawPlaylistsIcon(canvas, size)
                artworkId == "icon_artists" -> drawArtistsIcon(canvas, size)
                artworkId == "icon_albums" -> drawAlbumsIcon(canvas, size)
                artworkId == "icon_tab_mixes" -> drawTabMixesIcon(canvas, size)
                artworkId == "icon_tab_shuffles" -> drawTabShufflesIcon(canvas, size)
                artworkId == "icon_tab_library" -> drawTabLibraryIcon(canvas, size)
                artworkId == "icon_tab_offline" -> drawTabOfflineIcon(canvas, size)
                else -> drawDefaultFallback(canvas, size, artworkId)
            }

            val tempFile = createUniqueTempFile(destinationFile)
            return runCatching {
                destinationFile.parentFile?.mkdirs()
                FileOutputStream(tempFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                bitmap.recycle()
                if (tempFile.length() > 0 && hasValidImageHeader(tempFile)) {
                    if (destinationFile.exists()) destinationFile.delete()
                    tempFile.renameTo(destinationFile)
                } else {
                    tempFile.delete()
                    false
                }
            }.getOrElse {
                tempFile.delete()
                false
            }
        }

        internal fun createFavoriteBadgedArtwork(baseFile: File, destinationFile: File): Boolean {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(baseFile.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, 1024)
            }
            val source = BitmapFactory.decodeFile(baseFile.absolutePath, decodeOpts) ?: return false

            val size = 512
            val output: Bitmap
            try {
                output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(output)
                val cropSize = minOf(source.width, source.height)
                val left = (source.width - cropSize) / 2
                val top = (source.height - cropSize) / 2
                val srcRect = Rect(left, top, left + cropSize, top + cropSize)
                val dstRect = Rect(0, 0, size, size)
                val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(source, srcRect, dstRect, bitmapPaint)
                drawFavoriteHeartBadge(canvas, size)
            } finally {
                source.recycle()
            }

            val tempFile = createUniqueTempFile(destinationFile)
            return try {
                destinationFile.parentFile?.mkdirs()
                FileOutputStream(tempFile).use { out ->
                    output.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (tempFile.length() > 0 && hasValidImageHeader(tempFile)) {
                    if (destinationFile.exists()) destinationFile.delete()
                    tempFile.renameTo(destinationFile)
                } else {
                    tempFile.delete()
                    false
                }
            } catch (_: Exception) {
                tempFile.delete()
                false
            } finally {
                output.recycle()
            }
        }

        private fun drawFavoriteHeartBadge(canvas: Canvas, size: Int) {
            val s = size.toFloat()
            val radius = s * 0.18f
            val margin = s * 0.045f
            val cx = s - margin - radius
            val cy = s - margin - radius

            val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(120, 0, 0, 0)
                style = Paint.Style.FILL
            }
            canvas.drawCircle(cx, cy, radius + s * 0.012f, haloPaint)

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(232, 12, 16, 24)
                style = Paint.Style.FILL
            }
            canvas.drawCircle(cx, cy, radius, bgPaint)

            val borderWidth = s * 0.012f
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(225, 255, 255, 255)
                style = Paint.Style.STROKE
                strokeWidth = borderWidth
            }
            canvas.drawCircle(cx, cy, radius - borderWidth / 2f, borderPaint)

            val heartPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#F43F5E")
                style = Paint.Style.FILL
            }
            val hw = radius * 0.54f
            val hy = cy - hw * 0.08f
            val heartPath = Path().apply {
                moveTo(cx, hy - hw * 0.40f)
                cubicTo(
                    cx - hw * 0.36f, hy - hw * 1.08f,
                    cx - hw * 1.02f, hy - hw * 0.72f,
                    cx - hw * 1.02f, hy - hw * 0.12f
                )
                cubicTo(
                    cx - hw * 1.02f, hy + hw * 0.42f,
                    cx - hw * 0.34f, hy + hw * 0.80f,
                    cx, hy + hw * 1.02f
                )
                cubicTo(
                    cx + hw * 0.34f, hy + hw * 0.80f,
                    cx + hw * 1.02f, hy + hw * 0.42f,
                    cx + hw * 1.02f, hy - hw * 0.12f
                )
                cubicTo(
                    cx + hw * 1.02f, hy - hw * 0.72f,
                    cx + hw * 0.36f, hy - hw * 1.08f,
                    cx, hy - hw * 0.40f
                )
                close()
            }
            canvas.drawPath(heartPath, heartPaint)
        }

        private fun drawFullShuffleIcon(canvas: Canvas, size: Int) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor("#311B92"), Color.parseColor("#7C4DFF"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 28f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                setShadowLayer(16f, 0f, 8f, Color.argb(120, 0, 0, 0))
            }

            val p1 = Path().apply {
                moveTo(140f, 190f)
                lineTo(210f, 190f)
                cubicTo(260f, 190f, 260f, 322f, 310f, 322f)
                lineTo(345f, 322f)
            }
            canvas.drawPath(p1, strokePaint)

            val p2 = Path().apply {
                moveTo(140f, 322f)
                lineTo(210f, 322f)
                cubicTo(260f, 322f, 260f, 190f, 310f, 190f)
                lineTo(345f, 190f)
            }
            canvas.drawPath(p2, strokePaint)

            val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
                setShadowLayer(16f, 0f, 8f, Color.argb(120, 0, 0, 0))
            }

            val a1 = Path().apply {
                moveTo(330f, 160f)
                lineTo(380f, 190f)
                lineTo(330f, 220f)
                close()
            }
            canvas.drawPath(a1, arrowPaint)

            val a2 = Path().apply {
                moveTo(330f, 292f)
                lineTo(380f, 322f)
                lineTo(330f, 352f)
                close()
            }
            canvas.drawPath(a2, arrowPaint)
        }

        private fun drawRepeatAllIcon(canvas: Canvas, size: Int) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor("#B45309"), Color.parseColor("#F97316"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 28f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                setShadowLayer(16f, 0f, 8f, Color.argb(120, 0, 0, 0))
            }

            // Top left-to-right repeat bar
            val topPath = Path().apply {
                moveTo(148f, 244f)
                lineTo(148f, 204f)
                quadTo(148f, 180f, 174f, 180f)
                lineTo(342f, 180f)
            }
            canvas.drawPath(topPath, strokePaint)

            // Bottom right-to-left repeat bar
            val bottomPath = Path().apply {
                moveTo(364f, 268f)
                lineTo(364f, 308f)
                quadTo(364f, 332f, 338f, 332f)
                lineTo(170f, 332f)
            }
            canvas.drawPath(bottomPath, strokePaint)

            val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
                setShadowLayer(16f, 0f, 8f, Color.argb(120, 0, 0, 0))
            }

            val topArrow = Path().apply {
                moveTo(328f, 146f)
                lineTo(386f, 180f)
                lineTo(328f, 214f)
                close()
            }
            canvas.drawPath(topArrow, arrowPaint)

            val bottomArrow = Path().apply {
                moveTo(184f, 298f)
                lineTo(126f, 332f)
                lineTo(184f, 366f)
                close()
            }
            canvas.drawPath(bottomArrow, arrowPaint)
        }

        private fun drawFavoritesIcon(canvas: Canvas, size: Int) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor("#880E4F"), Color.parseColor("#FF4081"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val heartPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
                setShadowLayer(18f, 0f, 8f, Color.argb(140, 0, 0, 0))
            }

            val heartPath = Path().apply {
                moveTo(256f, 220f)
                cubicTo(210f, 140f, 130f, 190f, 130f, 265f)
                cubicTo(130f, 335f, 215f, 385f, 256f, 415f)
                cubicTo(297f, 385f, 382f, 335f, 382f, 265f)
                cubicTo(382f, 190f, 302f, 140f, 256f, 220f)
                close()
            }
            canvas.drawPath(heartPath, heartPaint)
        }

        private fun drawPartyJamIcon(canvas: Canvas, size: Int) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor("#E65100"), Color.parseColor("#FF9100"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
                setShadowLayer(16f, 0f, 8f, Color.argb(120, 0, 0, 0))
            }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 22f
                strokeCap = Paint.Cap.ROUND
                setShadowLayer(16f, 0f, 8f, Color.argb(120, 0, 0, 0))
            }

            // Speaker box and cone
            val speakerPath = Path().apply {
                moveTo(140f, 215f)
                lineTo(190f, 215f)
                lineTo(250f, 160f)
                lineTo(250f, 352f)
                lineTo(190f, 297f)
                lineTo(140f, 297f)
                close()
            }
            canvas.drawPath(speakerPath, fillPaint)

            // Sound waves
            canvas.drawArc(RectF(230f, 206f, 310f, 306f), -50f, 100f, false, strokePaint)
            canvas.drawArc(RectF(210f, 166f, 360f, 346f), -50f, 100f, false, strokePaint)
            canvas.drawArc(RectF(190f, 126f, 410f, 386f), -50f, 100f, false, strokePaint)
        }

        private fun drawGenreShuffleIcon(canvas: Canvas, size: Int) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor("#004D40"), Color.parseColor("#00BFA5"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
                setShadowLayer(14f, 0f, 6f, Color.argb(120, 0, 0, 0))
            }

            val xOffsets = floatArrayOf(146f, 196f, 246f, 296f, 346f)
            val topOffsets = floatArrayOf(240f, 160f, 200f, 130f, 260f)
            for (i in xOffsets.indices) {
                canvas.drawRoundRect(
                    RectF(xOffsets[i], topOffsets[i], xOffsets[i] + 24f, 365f),
                    12f, 12f, barPaint
                )
            }
        }

        private fun drawDecadeShuffleIcon(canvas: Canvas, size: Int) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor("#4A148C"), Color.parseColor("#FF5722"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            drawVinylRings(canvas, size, Color.parseColor("#FF9800"), "'ALL's")
        }

        private fun drawDecadeBadge(canvas: Canvas, size: Int, decade: Int) {
            val (c1, c2, accent) = when (decade) {
                1960 -> Triple("#D35400", "#F39C12", "#FFF3E0")
                1970 -> Triple("#8E44AD", "#E64A19", "#FFE0B2")
                1980 -> Triple("#8A2387", "#E94057", "#FCE4EC")
                1990 -> Triple("#134E5E", "#71B280", "#E8F5E9")
                2000 -> Triple("#0052D4", "#4364F7", "#E3F2FD")
                2010 -> Triple("#4B6CB7", "#182848", "#EDE7F6")
                else -> Triple("#3A1C71", "#D76D77", "#FCE4EC")
            }

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor(c1), Color.parseColor(c2),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val shortLabel = "'${decade.toString().takeLast(2)}s"
            drawVinylRings(canvas, size, Color.parseColor(accent), shortLabel)
        }

        private fun drawVinylRings(canvas: Canvas, size: Int, labelColor: Int, labelText: String) {
            val center = size / 2f
            val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(160, 15, 23, 42)
                style = Paint.Style.FILL
            }
            canvas.drawCircle(center, center, 195f, discPaint)

            val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(70, 255, 255, 255)
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            canvas.drawCircle(center, center, 175f, groovePaint)
            canvas.drawCircle(center, center, 150f, groovePaint)
            canvas.drawCircle(center, center, 125f, groovePaint)

            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 96f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                setShadowLayer(14f, 0f, 6f, Color.argb(160, 0, 0, 0))
            }
            val textY = center - ((labelPaint.descent() + labelPaint.ascent()) / 2f)
            canvas.drawText(labelText, center, textY, labelPaint)
        }

        private fun drawPlaylistsIcon(canvas: Canvas, size: Int) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor("#1E293B"), Color.parseColor("#0F172A"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 24f
                strokeCap = Paint.Cap.ROUND
                setShadowLayer(12f, 0f, 6f, Color.argb(120, 0, 0, 0))
            }
            val orangeBarPaint = Paint(barPaint).apply {
                color = Color.parseColor("#FF9800")
            }

            canvas.drawLine(150f, 180f, 310f, 180f, orangeBarPaint)
            canvas.drawLine(150f, 245f, 280f, 245f, barPaint)
            canvas.drawLine(150f, 310f, 250f, 310f, barPaint)

            // Music note glyph on right
            val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FF9800")
                style = Paint.Style.FILL
                setShadowLayer(12f, 0f, 6f, Color.argb(120, 0, 0, 0))
            }
            canvas.drawCircle(345f, 305f, 22f, notePaint)
            canvas.drawRect(357f, 210f, 369f, 305f, notePaint)
            canvas.drawRect(357f, 210f, 385f, 230f, notePaint)
        }

        private fun drawArtistsIcon(canvas: Canvas, size: Int) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor("#1E293B"), Color.parseColor("#0F172A"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
                setShadowLayer(14f, 0f, 6f, Color.argb(140, 0, 0, 0))
            }

            // Head
            canvas.drawCircle(256f, 195f, 65f, paint)

            // Shoulders
            val body = Path().apply {
                moveTo(145f, 360f)
                cubicTo(145f, 290f, 205f, 280f, 256f, 280f)
                cubicTo(307f, 280f, 367f, 290f, 367f, 360f)
                close()
            }
            canvas.drawPath(body, paint)
        }

        private fun drawAlbumsIcon(canvas: Canvas, size: Int) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor("#1E293B"), Color.parseColor("#0F172A"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val center = size / 2f
            val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0A0F1D")
                style = Paint.Style.FILL
                setShadowLayer(18f, 0f, 8f, Color.argb(160, 0, 0, 0))
            }
            canvas.drawCircle(center, center, 160f, discPaint)

            val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#334155")
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            canvas.drawCircle(center, center, 135f, groovePaint)
            canvas.drawCircle(center, center, 110f, groovePaint)
            canvas.drawCircle(center, center, 85f, groovePaint)

            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FF9800")
                style = Paint.Style.FILL
            }
            canvas.drawCircle(center, center, 55f, labelPaint)

            val centerHolePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0A0F1D")
                style = Paint.Style.FILL
            }
            canvas.drawCircle(center, center, 16f, centerHolePaint)
        }

        private fun drawDefaultFallback(canvas: Canvas, size: Int, artworkId: String) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    Color.parseColor("#18181B"), Color.parseColor("#27272A"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val center = size / 2f
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(50, 255, 255, 255)
                style = Paint.Style.STROKE
                strokeWidth = 4f
            }
            canvas.drawCircle(center, center, 150f, ringPaint)
            canvas.drawCircle(center, center, 110f, ringPaint)

            val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#A1A1AA")
                style = Paint.Style.FILL
            }
            canvas.drawCircle(center - 25f, center + 40f, 25f, notePaint)
            canvas.drawCircle(center + 35f, center + 25f, 25f, notePaint)
            canvas.drawRect(center - 5f, center - 45f, center + 5f, center + 40f, notePaint)
            canvas.drawRect(center + 55f, center - 60f, center + 65f, center + 25f, notePaint)
            canvas.drawRect(center - 5f, center - 60f, center + 65f, center - 35f, notePaint)
        }

        private fun drawTabMixesIcon(canvas: Canvas, size: Int) {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            val barWidth = 36f
            val cornerRadius = 18f
            val startX = 102f
            val stepX = 68f
            val heights = listOf(
                Pair(200f, 380f),
                Pair(130f, 420f),
                Pair(80f, 440f),
                Pair(150f, 410f),
                Pair(220f, 370f)
            )
            heights.forEachIndexed { i, (top, bottom) ->
                val left = startX + i * stepX
                canvas.drawRoundRect(RectF(left, top, left + barWidth, bottom), cornerRadius, cornerRadius, fillPaint)
            }
        }

        private fun drawTabShufflesIcon(canvas: Canvas, size: Int) {
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 34f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val p1 = Path().apply {
                moveTo(100f, 160f)
                lineTo(180f, 160f)
                cubicTo(235f, 160f, 275f, 352f, 330f, 352f)
                lineTo(375f, 352f)
            }
            val p2 = Path().apply {
                moveTo(100f, 352f)
                lineTo(180f, 352f)
                cubicTo(235f, 352f, 275f, 160f, 330f, 160f)
                lineTo(375f, 160f)
            }
            canvas.drawPath(p1, strokePaint)
            canvas.drawPath(p2, strokePaint)

            val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            val a1 = Path().apply {
                moveTo(355f, 120f)
                lineTo(420f, 160f)
                lineTo(355f, 200f)
                close()
            }
            val a2 = Path().apply {
                moveTo(355f, 312f)
                lineTo(420f, 352f)
                lineTo(355f, 392f)
                close()
            }
            canvas.drawPath(a1, arrowPaint)
            canvas.drawPath(a2, arrowPaint)
        }

        private fun drawTabLibraryIcon(canvas: Canvas, size: Int) {
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 30f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            val backPath = Path().apply {
                moveTo(110f, 180f)
                lineTo(110f, 390f)
                lineTo(350f, 390f)
            }
            canvas.drawPath(backPath, strokePaint)

            val cardRect = RectF(160f, 110f, 410f, 340f)
            val cardStroke = Paint(strokePaint).apply { strokeWidth = 26f }
            canvas.drawRoundRect(cardRect, 24f, 24f, cardStroke)

            canvas.drawCircle(245f, 275f, 28f, fillPaint)
            val stemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(RectF(261f, 175f, 277f, 275f), 8f, 8f, stemPaint)
            val flagPath = Path().apply {
                moveTo(277f, 175f)
                cubicTo(310f, 185f, 325f, 215f, 335f, 235f)
                cubicTo(325f, 210f, 305f, 195f, 277f, 195f)
                close()
            }
            canvas.drawPath(flagPath, fillPaint)
        }

        private fun drawTabOfflineIcon(canvas: Canvas, size: Int) {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 32f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }

            val center = size / 2f
            canvas.drawCircle(center, center, 160f, strokePaint)

            canvas.drawRoundRect(RectF(center - 16f, 165f, center + 16f, 290f), 10f, 10f, fillPaint)

            val arrowHead = Path().apply {
                moveTo(center - 65f, 275f)
                lineTo(center, 345f)
                lineTo(center + 65f, 275f)
                close()
            }
            canvas.drawPath(arrowHead, fillPaint)
        }

        /**
         * Copies asset-based artwork directly to the disk cache or downloads remote HTTP artwork.
         */
        fun copyOrDownloadArtworkToCache(context: Context, urlStr: String, destinationFile: File): Boolean {
            if (urlStr.startsWith("asset:///")) {
                val assetPath = urlStr.removePrefix("asset:///")
                val tempFile = createUniqueTempFile(destinationFile)
                return runCatching {
                    context.assets.open(assetPath).use { input ->
                        destinationFile.parentFile?.mkdirs()
                        FileOutputStream(tempFile).use { output ->
                            input.copyTo(output)
                        }
                        if (tempFile.length() > 0 && hasValidImageHeader(tempFile)) {
                            if (destinationFile.exists()) destinationFile.delete()
                            tempFile.renameTo(destinationFile)
                        } else {
                            tempFile.delete()
                            false
                        }
                    }
                }.getOrElse {
                    tempFile.delete()
                    false
                }
            }
            return downloadArtworkToCache(urlStr, destinationFile)
        }

        /**
         * Downloads artwork image to disk cache, following HTTP redirects and using
         * stream-to-file buffering to avoid BitmapFactory chunked stream decoding errors.
         */
        fun downloadArtworkToCache(urlStr: String, destinationFile: File): Boolean {
            var currentUrl = urlStr
            var redirects = 0
            while (redirects < 5) {
                var conn: HttpURLConnection? = null
                val tempFile = createUniqueTempFile(destinationFile)
                try {
                    val url = URL(currentUrl)
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000
                        readTimeout = 8000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", "OpenPlayer-Automotive/1.0 (Android; Linux)")
                    }
                    conn.connect()
                    val code = conn.responseCode
                    if (code == HttpURLConnection.HTTP_MOVED_TEMP ||
                        code == HttpURLConnection.HTTP_MOVED_PERM ||
                        code == HttpURLConnection.HTTP_SEE_OTHER ||
                        code == 307 || code == 308
                    ) {
                        val location = conn.getHeaderField("Location") ?: return false
                        val nextUrl = if (location.startsWith("http://") || location.startsWith("https://")) {
                            location
                        } else {
                            URL(url, location).toString()
                        }
                        if (!isSafeRedirectTarget(urlStr, nextUrl)) {
                            Log.w(TAG, "Blocked unsafe artwork redirect")
                            return false
                        }
                        currentUrl = nextUrl
                        redirects++
                        continue
                    }
                    if (code == HttpURLConnection.HTTP_OK) {
                        destinationFile.parentFile?.mkdirs()
                        var totalBytes = 0L
                        var exceededLimit = false
                        conn.inputStream.use { input ->
                            FileOutputStream(tempFile).use { output ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    totalBytes += read
                                    if (totalBytes > MAX_ARTWORK_BYTES) {
                                        exceededLimit = true
                                        break
                                    }
                                    output.write(buffer, 0, read)
                                }
                            }
                        }
                        if (!exceededLimit && tempFile.length() > 0 && hasValidImageHeader(tempFile)) {
                            if (destinationFile.exists()) destinationFile.delete()
                            return tempFile.renameTo(destinationFile)
                        }
                        tempFile.delete()
                        return false
                    }
                    return false
                } catch (e: Exception) {
                    tempFile.delete()
                    val redactedUrl = currentUrl.substringBefore('?')
                    Log.w(TAG, "Failed downloading artwork from $redactedUrl")
                    return false
                } finally {
                    conn?.disconnect()
                    if (tempFile.exists()) {
                        tempFile.delete()
                    }
                }
            }
            return false
        }

        /**
         * Synchronously loads or fetches a Bitmap, backed by the local disk cache and
         * safe file decoding.
         */
        fun loadBitmap(context: Context, config: ServerConnectionConfig, artworkId: String?, sizePx: Int): Bitmap? {
            if (artworkId.isNullOrBlank()) return null
            val cacheFile = getCachedArtworkFile(context, artworkId)
            withArtworkLock(artworkId) {
                if (!cacheFile.exists() || cacheFile.length() == 0L || !hasValidImageHeader(cacheFile)) {
                    if (cacheFile.exists()) {
                        cacheFile.delete()
                    }
                    if (isSpecialIconId(artworkId)) {
                        generateIconOrFallback(artworkId, cacheFile)
                    } else {
                        val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
                        val url = provider.buildArtworkUrl(config, artworkId, sizePx)
                        if (!copyOrDownloadArtworkToCache(context, url, cacheFile) || !hasValidImageHeader(cacheFile)) {
                            cacheFile.delete()
                        }
                    }
                }
            }
            return if (cacheFile.exists() && cacheFile.length() > 0L && hasValidImageHeader(cacheFile)) {
                try {
                    BitmapFactory.decodeFile(cacheFile.absolutePath)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed decoding cached artwork bitmap", e)
                    null
                }
            } else {
                null
            }
        }
    }
}
