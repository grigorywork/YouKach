package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.util.Locale

class SocialCollectionsTest {
    private val tiktok = "https://www.tiktok.com/@demo"
    private val collection = "$tiktok/collection/Sample-7200000000000000001"
    private val instagram = "https://www.instagram.com/"
    private val profile = "${instagram}example.user/"
    private val tag = "${instagram}explore/tags/demo/"
    private val number = "7200000000000000100"

    private fun canonical(url: String): String? {
        val uri = URI(url)
        return SocialCollections.canonical(uri, uri.host.lowercase(Locale.ROOT).removePrefix("www."))
    }

    @Test fun profilesAndReelsUseThePublicUserExtractor() {
        for ((raw, url) in listOf(
            "http://m.tiktok.com/@demo/?lang=en" to tiktok,
            "https://instagram.com/example.user/?igsh=abc" to profile,
            "https://m.instagram.com/example.user/reels/" to profile
        )) {
            assertEquals(url, canonical(raw))
            assertEquals(url, canonical(url))
            assertEquals(url, Links.extract(raw))
            assertTrue(Links.collection(url))
            assertNull(Links.firstSupported(raw)?.playlist)
            assertTrue(SocialCollections.isChannel(url))
            assertFalse(SocialCollections.isPlaylist(url))
        }
    }

    @Test fun publicCollectionsAreStableAndKeepEncodedNames() {
        val emoji = "$tiktok/collection/%F0%9F%98%82-7111887189571160875"
        for ((raw, url) in listOf(
            "$collection/?lang=ru" to collection,
            emoji to emoji,
            "https://instagram.com/explore/tags/demo/?utm=x" to tag
        )) {
            assertEquals(url, canonical(raw))
            assertEquals(url, canonical(url))
            assertEquals(url, Links.firstSupported(raw)?.playlist)
            assertTrue(Links.collection(url))
            assertTrue(SocialCollections.isPlaylist(url))
            assertFalse(SocialCollections.isChannel(url))
        }
    }

    @Test fun reservedRoutesSingleVideosAndDifferentListTypesDoNotBecomeProfiles() {
        for (invalid in listOf(
            "https://www.instagram.com.evil.org/example/", "https://user@instagram.com/example/",
            "https://instagram.com:443/example/", "https://instagram.com/../", "${instagram}ex..ample/",
            "${instagram}accounts/", "${instagram}Explore/", "${instagram}stories/", "${instagram}reels/",
            "${instagram}reel/Sample_0/", "${instagram}p/Sample_0/", "${profile}reels/Sample_0/",
            "${instagram}explore/tags/ab%2Fcd/", "https://tiktok.com/@../", "https://tiktok.com/@demo:80",
            "$tiktok/video/$number", "$tiktok/playlist/Sample-7200000000000000001",
            "$tiktok/collection/%2Ftest-1", "$tiktok/collection/test-abc", "$tiktok/collection/-123"
        )) assertNull(invalid, canonical(invalid))
    }

    @Test fun flatEntriesPreserveVideoAuthorsAndDropQueryStrings() {
        val entry = "https://www.tiktok.com/@another.author/video/$number"
        assertEquals(entry, SocialCollections.entryUrl(collection, number, "$entry?lang=de"))
        assertEquals("$tiktok/video/$number", SocialCollections.entryUrl(tiktok, number, null))
        assertEquals("https://www.tiktok.com/share/video/$number", SocialCollections.entryUrl(collection, number, null))
        val post = "${instagram}p/Sample_0/"
        assertEquals(post, SocialCollections.entryUrl(tag, "Sample_0", "https://instagram.com/p/Sample_0"))
        assertEquals(post, SocialCollections.entryUrl(profile, "Sample_0", null))
        assertEquals("${instagram}reel/Sample_0/", SocialCollections.entryUrl(profile, "Sample_0", "${profile}reels/Sample_0/"))
    }

    @Test fun foreignNestedAndMismatchedEntriesAreRejected() {
        for (entry in listOf(
            "${instagram}p/$number/", "$tiktok/video/100", "$tiktok/photo/$number", collection,
            "content://media/downloads/$number", "https://user@tiktok.com/@demo/video/$number",
            "https://tiktok.com.evil.org/@demo/video/$number", "https://vt.tiktok.com/$number/"
        )) assertNull(entry, SocialCollections.entryUrl(collection, number, entry))
        assertNull(SocialCollections.entryUrl(profile, "Sample_0", "${instagram}p/Sample_1/"))
        assertNull(SocialCollections.entryUrl(profile, "Sample_0", "https://example.test/p/Sample_0"))
        assertNull(SocialCollections.entryUrl(profile, "../escape", null))
        assertNull(SocialCollections.entryUrl(collection, "-$number", null))
        assertNull(SocialCollections.entryUrl("https://example.test/", "Sample_0", null))
    }
}
