package ru.youkach.app

import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class VkPlaylistTest {
    private val playlist = "https://vkvideo.ru/playlist/-900_45"
    private val video = "https://vkvideo.ru/video-900_75"

    @Test fun directAndMobileSharesSelectPlaylistMode() {
        for (link in listOf(
            "$playlist/?from=feed", "vk.com/video/playlist/-900_45",
            "m.vk.com/video/playlist/-900_45/", "https://vk.ru/video/playlist/-900_45",
            "m.vkvideo.ru/playlist/-900_45", "https://vk.com/video?z=playlist%2F-900_45",
            "https://vk.com/videos-900?section=album_45", "vk.com/videos-900?section=playlist_45"
        )) {
            val parsed = requireNotNull(Links.firstPasted(sequenceOf("Смотри «$link»."))) { link }
            assertEquals(link, playlist, parsed.canonical)
            assertEquals(link, playlist, parsed.playlist)
            assertTrue(Links.isPlaylist(parsed.canonical))
            assertTrue(Links.collection(parsed.canonical))
        }
        for (id in listOf("900_45","900_-2","-900_-2")) {
            val url = "https://vkvideo.ru/playlist/$id"
            assertEquals(url, Links.extract(url))
        }
    }

    @Test fun openVideoStillOffersTheParentPlaylist() {
        for (url in listOf("$playlist?z=video-900_75", "$video?list=pl_-900_45",
            "vk.com/videos-900?z=video-900_75%2Fpl_-900_45",
            "https://vk.com/video/playlist/-900_45?z=video-900_75%2Fpl_-900_45")) {
            assertEquals(url, video, Links.extract(url))
            assertEquals(url, playlist, Links.firstSupported(url)?.playlist)
        }
        assertFalse(Links.collection(video))
        assertNull(Links.firstSupported("$video?list=ln-sample")?.playlist)
        assertNull(Links.firstSupported("$video?list=af123")?.playlist)
        assertEquals("$video?list=af123", Links.extract("$video?list=af123"))
    }

    @Test fun arbitraryCollectionsAndNonVideoLinksAreRejected() {
        for (bad in listOf("https://vkvideo.ru/playlist/abc_4","$playlist/other",
            "vkvideo.ru/playlist/-1_2%2Fother", "vkvideo.ru/playlist/1_4_extra",
            "https://vkvideo.ru.other.test/playlist/-1_4","https://guest@vkvideo.ru/playlist/-1_4",
            "https://vkvideo.ru:8080/playlist/1_2","vk.com/audio_playlist-1_4",
            "https://example.test/playlist/1_2", "vk.com/videos-900?section=not_supported",
            "vk.com/video?z=https%3A%2F%2Fexample.test%2Fplaylist%2F1_2")) {
            assertNull(bad,Links.extract(bad))
        }
    }

    @Test fun loaderListsOnceThenRequestsOneVideoPerTask() {
        val list = DownloadRequests.list(playlist).buildCommand()
        assertTrue(list.containsAll(listOf("--yes-playlist","--flat-playlist","--lazy-playlist","--skip-download",playlist)))
        assertFalse("--no-playlist" in list)
        assertThrows(IllegalArgumentException::class.java) { DownloadRequests.inspect(playlist) }
        assertThrows(IllegalArgumentException::class.java) { DownloadRequests.list(video) }
        val row = requireNotNull(parseEntry("""{"id":"-900_75","url":"https://example.test/ignore"}""",source = VkLinks.PLAYLIST))
        val t = row.second.task(720,"content://documents/tree/test")
        assertEquals(video,t.url)
        assertEquals("content://documents/tree/test",t.folder)
        assertEquals(720,t.quality)
        val command = DownloadRequests.download(t, File("."), null).buildCommand()
        assertTrue("--no-playlist" in command)
        assertEquals(video,command.last())
        assertFalse(playlist in command)
        assertThrows(IllegalArgumentException::class.java) {
            DownloadRequests.download(t.copy(url=playlist), File("."), null)
        }
    }

    @Test fun vkRowsUseTheirOwnNamespaceEvenAtElevenCharacters() {
        val id = "-12345_6789"
        val row = """{"id":"$id","playlist_title":"Плейлист","title":"Тест","duration":52}"""
        val entry = requireNotNull(parseEntry(row,source = VkLinks.PLAYLIST))
        assertEquals("Плейлист",entry.first)
        assertEquals(Entry("https://vkvideo.ru/video$id","Тест",52),entry.second)
        assertEquals(Links.WATCH+id,parseEntry(row)?.second?.url)
        assertNull(parseEntry("""{"id":"abcdefghijk"}""",source = VkLinks.PLAYLIST))
        for (bad in listOf("123","-1_-12","1_2/3","1_2?list=123","../etc","abc_1","1_2_3"))
            assertNull(bad, parseEntry("""{"id":"$bad"}""",source = VkLinks.PLAYLIST))
        assertNull(parseEntry("""{"id":"-1_2","availability":"private"}""",source = VkLinks.PLAYLIST))
        assertNull(parseEntry("""{"id":"-1_2","live_status":"is_live"}""",source = VkLinks.PLAYLIST))
        assertEquals("Плейлист VK Видео" to Entry(video,"Видео -900_75",0),
            parseEntry("""{"id":"-900_75"}""",source = VkLinks.PLAYLIST))
    }

    @Test fun twoPagesProduceOneOrderedQueueAndSkipUnavailableItems() = runBlocking {
        withTimeout(10_000) {
            val feed = Catalog(playlist)
            val gate = CompletableDeferred<Unit>()
            val done = CompletableDeferred<String?>()
            try {
                feed.loadFrom(Dispatchers.Default.limitedParallelism(1)) { emit ->
                    emit("""{"id":"-900_75"}""")
                    gate.await()
                    emit("""{"id":"42_9"}""")
                    emit("""{"id":"-900_75"}""")
                    emit("""{"id":"-900_3","availability":"needs_auth"}""")
                    emit("""{"id":"-900_76"}""")
                }
                val all = feed.state.first { it.videos.isNotEmpty() }.videos.toMutableList()
                feed.follow({ all.addAll(it) }, { done.complete(it) })
                feed.detach()
                gate.complete(Unit)
                assertNull(done.await())
                assertEquals(listOf(video,"https://vkvideo.ru/video42_9","https://vkvideo.ru/video-900_76"),
                    all.map { it.url })
                assertEquals(all,feed.state.value.videos)
            } finally { feed.stop() }
        }
    }
}
