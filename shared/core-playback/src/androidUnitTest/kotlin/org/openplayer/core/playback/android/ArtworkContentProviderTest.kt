package org.openplayer.core.playback.android

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ArtworkContentProviderTest {

    @Test
    fun testArtworkCacheFileNameSanitization() {
        val safeName = "album/special:id?123".replace(Regex("[^a-zA-Z0-9._-]"), "_")
        assertEquals("album_special_id_123", safeName)
    }

    @Test
    fun testIsSpecialIconId() {
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_full_shuffle"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_repeat_all"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_favorites_shuffle"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_party_jam"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_genre_shuffle"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_decade_shuffle"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("badge_decade_1980"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("badge_decade_2000"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_playlists"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_artists"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_albums"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_tab_mixes"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_tab_shuffles"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_tab_library"))
        assertTrue(ArtworkContentProvider.isSpecialIconId("icon_tab_offline"))
        kotlin.test.assertFalse(ArtworkContentProvider.isSpecialIconId("album_12345"))
        kotlin.test.assertFalse(ArtworkContentProvider.isSpecialIconId("playlist_6789"))
        kotlin.test.assertFalse(ArtworkContentProvider.isSpecialIconId("track_abc"))
    }

    @Test
    fun testArtworkCacheFileStructure() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "test_art_cache")
        tempDir.mkdirs()
        val file = File(tempDir, "art_test123.jpg")
        file.writeBytes(byteArrayOf(1, 2, 3))

        assertTrue(file.exists())
        assertEquals(3L, file.length())

        file.delete()
        tempDir.delete()
    }

    @Test
    fun testHasValidImageHeaderBytesRejectsCorruptOrHtmlPayloads() {
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val webpHeader = "RIFF1234WEBP".encodeToByteArray()
        val htmlPayload = "<html><body>404</body></html>".encodeToByteArray()

        assertTrue(ArtworkContentProvider.hasValidImageHeaderBytes(pngHeader))
        assertTrue(ArtworkContentProvider.hasValidImageHeaderBytes(jpegHeader))
        assertTrue(ArtworkContentProvider.hasValidImageHeaderBytes(webpHeader))
        assertFalse(ArtworkContentProvider.hasValidImageHeaderBytes(htmlPayload))
        assertFalse(ArtworkContentProvider.hasValidImageHeaderBytes(byteArrayOf()))
        assertFalse(ArtworkContentProvider.hasValidImageHeaderBytes(byteArrayOf(0x89.toByte())))
    }

    @Test
    fun testFallbackArtworkFileIsSeparateFromMainCacheAndTempFilesAreUnique() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "test_art_cache_${System.nanoTime()}")
        try {
            val cacheFile = ArtworkContentProvider.getCachedArtworkFile(tempDir, "track-123")
            val fallbackFile = ArtworkContentProvider.getFallbackArtworkFile(tempDir, "track-123")
            assertNotEquals(cacheFile.name, fallbackFile.name)

            val tmp1 = ArtworkContentProvider.createUniqueTempFile(cacheFile)
            val tmp2 = ArtworkContentProvider.createUniqueTempFile(cacheFile)
            assertNotEquals(tmp1.name, tmp2.name)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testIsValidArtworkIdRejectsInjectionAndTraversal() {
        assertTrue(ArtworkContentProvider.isValidArtworkId("album_123-abc.png"))
        assertTrue(ArtworkContentProvider.isValidArtworkId("icon_full_shuffle"))
        assertTrue(ArtworkContentProvider.isValidArtworkId("badge_decade_1980"))

        assertFalse(ArtworkContentProvider.isValidArtworkId(null))
        assertFalse(ArtworkContentProvider.isValidArtworkId(""))
        assertFalse(ArtworkContentProvider.isValidArtworkId("   "))
        assertFalse(ArtworkContentProvider.isValidArtworkId("../etc/passwd"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("album..id"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("album/123"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("album\\123"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("album?api_key=leak"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("album&extra=1"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("album#frag"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("album%3Fid"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("album id"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("a".repeat(129)))
    }

    @Test
    fun testIsSafeRedirectTargetBlocksCrossHostAndDowngrades() {
        assertTrue(
            ArtworkContentProvider.isSafeRedirectTarget(
                "https://jf.example.com/Items/1/Images/Primary",
                "https://jf.example.com/Items/2/Images/Primary"
            )
        )
        assertTrue(
            ArtworkContentProvider.isSafeRedirectTarget(
                "http://192.168.1.50:8096/Items/1/Images/Primary",
                "http://192.168.1.50:8096/Items/2/Images/Primary"
            )
        )
        assertFalse(
            ArtworkContentProvider.isSafeRedirectTarget(
                "https://jf.example.com/Items/1/Images/Primary",
                "https://evil.example.net/steal"
            )
        )
        assertFalse(
            ArtworkContentProvider.isSafeRedirectTarget(
                "https://jf.example.com/Items/1/Images/Primary",
                "http://jf.example.com/Items/2/Images/Primary"
            )
        )
        assertFalse(
            ArtworkContentProvider.isSafeRedirectTarget(
                "https://jf.example.com/Items/1/Images/Primary",
                "file:///etc/passwd"
            )
        )
    }

    @Test
    fun testFavoriteBadgedArtworkIdHelpersAndValidation() {
        assertEquals("favbadge_alb_123", ArtworkContentProvider.toFavoriteBadgedArtworkId("alb_123"))
        assertEquals("favbadge_alb_123", ArtworkContentProvider.toFavoriteBadgedArtworkId("favbadge_alb_123"))

        assertTrue(ArtworkContentProvider.isFavoriteBadgedArtworkId("favbadge_alb_123"))
        assertFalse(ArtworkContentProvider.isFavoriteBadgedArtworkId("alb_123"))
        assertFalse(ArtworkContentProvider.isFavoriteBadgedArtworkId(ArtworkContentProvider.FAVORITE_BADGE_PREFIX))
        assertFalse(ArtworkContentProvider.isFavoriteBadgedArtworkId(null))

        assertEquals("alb_123", ArtworkContentProvider.stripFavoriteBadgePrefix("favbadge_alb_123"))
        assertEquals("alb_123", ArtworkContentProvider.stripFavoriteBadgePrefix("alb_123"))

        assertTrue(ArtworkContentProvider.isValidArtworkId("favbadge_alb_123"))
        assertTrue(ArtworkContentProvider.isValidArtworkId("favbadge_${"a".repeat(128)}"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("favbadge_${"a".repeat(129)}"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("favbadge_../etc/passwd"))
        assertFalse(ArtworkContentProvider.isValidArtworkId("favbadge_favbadge_abc"))
    }

    @Test
    fun testFavoriteBadgedCacheAndFallbackFilesAreSeparateFromBase() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "test_favbadge_cache_${System.nanoTime()}")
        try {
            val baseCache = ArtworkContentProvider.getCachedArtworkFile(tempDir, "alb_123")
            val badgedCache = ArtworkContentProvider.getCachedArtworkFile(tempDir, "favbadge_alb_123")
            val baseFallback = ArtworkContentProvider.getFallbackArtworkFile(tempDir, "alb_123")
            val badgedFallback = ArtworkContentProvider.getFallbackArtworkFile(tempDir, "favbadge_alb_123")

            val names = setOf(baseCache.name, badgedCache.name, baseFallback.name, badgedFallback.name)
            assertEquals(4, names.size)
            assertEquals("art_favbadge_alb_123.png", badgedCache.name)
            assertEquals("fallback_favbadge_alb_123.png", badgedFallback.name)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testCalculateSampleSizeDownsamplesLargeDimensions() {
        assertEquals(1, ArtworkContentProvider.calculateSampleSize(512, 512))
        assertEquals(1, ArtworkContentProvider.calculateSampleSize(1024, 1024))
        assertEquals(2, ArtworkContentProvider.calculateSampleSize(2048, 2048))
        assertEquals(4, ArtworkContentProvider.calculateSampleSize(4096, 2000))
        assertEquals(1, ArtworkContentProvider.calculateSampleSize(0, 0))
    }
}
