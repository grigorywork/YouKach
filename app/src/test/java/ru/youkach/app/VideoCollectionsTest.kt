package ru.youkach.app

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class VideoCollectionsTest {
    private val rt = "https://rutube.ru/"
    private val dzen = "https://dzen.ru/"
    private val rtId = "3eac3b4561676c17df9132a9a1e62e3e"
    private val zenId = "6002240ff8b1af50bb2da5e3"
    private val channels = mapOf(
        "rutube.ru/channel/100" to "${rt}channel/100/",
        "m.rutube.ru/video/person/313878/?utm=x" to "${rt}video/person/313878/",
        "rutube.ru/u/rutube/videos/" to "${rt}u/rutube/videos/",
        "rutube.ru/channel/639184/shorts/" to "${rt}channel/639184/shorts/",
        "vk.com/video/@mobidevices/all" to "https://vkvideo.ru/@mobidevices",
        "vk.com/videos-900?section=all" to "https://vkvideo.ru/@club900",
        "vk.ru/videos12?section=uploaded" to "https://vkvideo.ru/@id12?section=uploaded",
        "vkvideo.ru/@studio?section=uploaded" to "https://vkvideo.ru/@studio?section=uploaded",
        "dzen.ru/id/606fd806cc13cb3c58c05cf5" to "${dzen}id/606fd806cc13cb3c58c05cf5",
        "zen.yandex.ru/author_name/videos?foo=1" to "${dzen}author_name",
        "tiktok.com/@demo" to "https://www.tiktok.com/@demo",
        "instagram.com/example.user/reels/" to "https://www.instagram.com/example.user/"
    )
    private val playlists = mapOf(
        "rutube.ru/plst/308547?utm=abc" to "${rt}plst/308547/",
        "rutube.ru/tags/video/1800/" to "${rt}tags/video/1800/",
        "rutube.ru/metainfo/tv/42" to "${rt}metainfo/tv/42/",
        "tiktok.com/@demo/collection/animals-1234" to "https://www.tiktok.com/@demo/collection/animals-1234",
        "instagram.com/explore/tags/demo" to "https://www.instagram.com/explore/tags/demo/"
    )

    @Test fun collectionsHaveOneCanonicalAddressAndNeverStartQuickShare() {
        for ((raw, canonical) in channels + playlists) {
            val parsed = requireNotNull(Links.firstSupported("Смотри «$raw»")) { raw }
            assertEquals(raw, canonical, parsed.canonical)
            assertEquals(raw, canonical, Links.extract(canonical))
            assertTrue(raw, Links.collection(canonical))
            assertEquals(raw, raw in playlists, Links.isPlaylist(canonical))
            assertEquals(raw, playlists[raw], parsed.playlist)
            assertTrue(raw, QuickShare.receive(parsed, true) is QuickShare.Problem)
            assertThrows(IllegalArgumentException::class.java) { DownloadRequests.inspect(canonical) }
            val task = Transfer(canonical, "Test", "auto", 720, "mp4", 0)
            assertThrows(IllegalArgumentException::class.java) { DownloadRequests.download(task, File("."), null) }
            val command = requireNotNull(DownloadRequests.list(canonical).buildCommand())
            assertTrue(raw, "--yes-playlist" in command && "--flat-playlist" in command && "--lazy-playlist" in command)
        }
    }

    @Test fun rejectUnrelatedPagesAndNestedTargets() {
        for (raw in listOf("https://rutube.ru/channel/21/playlists", "https://rutube.ru/u/test/other",
            "https://rutube.ru.evil.org/channel/100", "https://dzen.ru/news", "https://dzen.ru/id/xx",
            "https://dzen.ru/author/media/123", "https://dzen.ru/author%2Fvideos",
            "https://vkvideo.ru/@a/other", "https://vk.com/video/@../../bad", "https://vk.com/videos12?z=unsafe",
            "https://vkvideo.ru/@demo?section=untrusted", "https://vkvideo.ru/@a%2fb")) {
            assertNull(raw, Links.extract(raw))
        }
        assertEquals("https://vkvideo.ru/video-9_2", Links.extract("vkvideo.ru/@demo?z=video-9_2"))
    }

    @Test fun collectionRowsNeverSwitchSitesOrRecurse() {
        for (source in listOf("${rt}channel/1/", "${rt}plst/123/", "${dzen}author")) {
            for (bad in listOf("${rt}plst/42/", "${dzen}author", "https://evil.org/video/$rtId/",
                "https://rutube.ru@evil.org/video/$rtId/", "http://localhost/watch/$zenId",
                "https://youtube.com/watch?v=abcdefghijk", "file:///sdcard/movie.mp4")) {
                assertNull(bad, parseEntry("""{"id":"$rtId","url":"$bad"}""", source))
            }
        }
        assertNull(parseEntry("""{"id":"$zenId","availability":"private"}""", "${dzen}author"))
        assertNull(parseEntry("""{"id":"$rtId","live_status":"is_live"}""", "${rt}channel/1/"))
    }

    @Test fun queuedItemsRemainIndividualAndDuplicatesDisappear() = runBlocking {
        withTimeout(10_000) {
            for ((source, row, expected) in listOf(
                Triple("https://vkvideo.ru/@example", """{"id":"-10_42"}""", "https://vkvideo.ru/video-10_42"),
                Triple("${rt}channel/1/", """{"id":"id","url":"${rt}video/$rtId/?x=42"}""", "${rt}video/$rtId/"),
                Triple("${rt}plst/23/", """{"id":"$rtId"}""", "${rt}video/$rtId/"),
                Triple("${dzen}example", """{"webpage_url":"${dzen}video/watch/$zenId"}""", "${dzen}video/watch/$zenId"),
                Triple("https://www.instagram.com/demo/", """{"id":"Abcdef","url":"https://www.instagram.com/p/Abcdef/"}""", "https://www.instagram.com/p/Abcdef/"),
                Triple("https://www.tiktok.com/@demo", """{"id":"1234567890123456789"}""", "https://www.tiktok.com/@demo/video/1234567890123456789")
            )) {
                val list = Catalog(source)
                try {
                    list.loadFrom(Dispatchers.Default.limitedParallelism(1)) { emit ->
                        emit(row)
                        emit(row)
                        emit("""{"id":"unavailable","availability":"private"}""")
                    }
                    val result = list.state.first { !it.loading }
                    assertNull(source, result.problem)
                    val task = result.videos.single().task(720, "chosen")
                    assertEquals(source, expected, task.url)
                    assertFalse(Links.collection(task.url))
                    val command = DownloadRequests.download(task, File("."), null).buildCommand()
                    assertTrue("--no-playlist" in command)
                    assertTrue(expected in command)
                    assertEquals("chosen", task.folder)
                } finally { list.stop() }
            }
        }
    }
}
