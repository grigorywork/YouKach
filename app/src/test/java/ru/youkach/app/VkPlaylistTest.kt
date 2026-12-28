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
            "vkvideo.ru/video/playlist/-900_45", "$playlist/?from=feed", "vk.com/video/playlist/-900_45",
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

    @Test fun missingVideoIdUsesOnlyAnUnambiguousVkLink() {
        assertEquals(video, parseEntry("""{"url":"https://vk.com/video-900_75?from=feed"}""", playlist)?.second?.url)
        for (link in listOf("https://example.com/video-900_75", "https://vk.com@evil.test/video-900_75",
            "https://vk.com:4000/video-900_75", "https://vk.com/video/playlist/-900_45", "https://vk.com/audio-900_75")) {
            assertNull(parseEntry("""{"url":"$link"}""", playlist))
        }
        assertNull(parseEntry("""{"url":"$video","availability":"private"}""", playlist))
        assertNull(parseEntry("""{"url":"$video","id":"invalid"}""", playlist))
    }

    @Test fun fallbackReadsOnlyThisPlaylistsPublicCards() = runBlocking {
        val pages = mutableListOf<String>()
        val rows = mutableListOf<Entry>()
        PublicCollections.list(playlist, { row ->
            val (name, entry) = requireNotNull(parseEntry(row, playlist))
            assertEquals(PublicCollections.VK_PARTIAL, name)
            rows.add(entry)
        }, read = { url ->
            pages.add(url)
            if (url == playlist) """
                <title>ВК</title>
                <a href="/video-900_75?list=pl_-900_45&amp;from=x" title="Первый"></a>
                <a href="/video-900_33?list=pl_-900_44">Соседний плейлист</a>
                <a href="/video-900_11">Рекомендации</a>
                <a href="https://invalid.test/video-900_9?list=pl_-900_45">Не ВК</a>
                <a href="//vk.com/video-900_3?list=pl_-900_45">Другой сайт</a>
                <script>const text = '<a href="/video-900_5?list=pl_-900_45">Скрытый</a>'</script>
                <link rel="next" href="?page=2">
            """ else """
                <a href="https://vk.com/video-900_75?list=playlist_-900_45">Повтор</a>
                <a href="/playlist/-900_45?z=video15_42%2Fpl_-900_45">Второй</a>
            """
        }) { throw java.io.IOException("No matching section -123403_429") }
        assertEquals(listOf(playlist, "$playlist?page=2"), pages)
        assertEquals(listOf(Entry(video, "Первый", 0), Entry("https://vkvideo.ru/video15_42", "Второй", 0)), rows)
        assertEquals(listOf("mp4", "m4a", "mp3"), listOf(720, AUDIO_LIMIT, AUDIO_MP3_LIMIT).map { rows.first().task(it).ext })
    }

    @Test fun emptyResponseCannotStartDownloadsFromRecommendations() = runBlocking {
        var requests = 0
        val error = runCatching {
            PublicCollections.list(playlist, { fail("unexpected video") }, read = {
                requests++
                """<a href="/video-900_1">Рекомендуем</a>"""
            }) { emit -> emit("""{"availability":"private","id":"-900_75"}""") }
        }.exceptionOrNull()
        assertTrue(error is UserProblem)
        assertEquals(PublicCollections.VK_EMPTY, error?.message)
        assertEquals(1, requests)
    }

    @Test fun blockedAndCancelledRequestsNeverTryAnotherSource() = runBlocking {
        for (cause in listOf(java.io.IOException("HTTP Error 403: Forbidden"), java.io.IOException("429 Too Many Requests"),
            java.io.IOException("Login required"), InterruptedException(), CancellationException(), UserProblem("Остановка"))) {
            val error = runCatching {
                PublicCollections.list(playlist, { fail() }, read = { error("unexpected fallback") }) {
                    throw cause
                }
            }.exceptionOrNull()
            if (cause is java.io.IOException) assertTrue(error is UserProblem) else assertSame(cause, error)
        }
    }

    @Test fun unauthorizedDoesNotRequestAPublicPage() = runBlocking {
        for (reason in listOf("HTTP Error 401", "failed: 401", "401 Unauthorized")) {
            val failure = runCatching {
                PublicCollections.list(playlist, { fail() }, read = { error("unexpected second request") }) {
                    throw java.io.IOException(reason)
                }
            }.exceptionOrNull()
            assertTrue(failure is UserProblem)
            assertTrue(failure?.message.orEmpty().contains("без входа"))
        }
    }

    @Test fun noReplayAfterAValidRowOrConsumerFailure() = runBlocking {
        val row = """{"id":"-900_75"}"""
        val entries = mutableListOf<String>()
        val error = java.io.IOException("partial")
        val actual = runCatching {
            PublicCollections.list(playlist, { entries.add(it) }, read = { error("unexpected fallback") }) {
                it(row)
                throw error
            }
        }.exceptionOrNull()
        assertSame(error, actual)
        assertEquals(listOf(row), entries)
        val consumer = runCatching {
            PublicCollections.list(playlist, { throw error }, read = { error("unexpected fallback") }) { it(row) }
        }.exceptionOrNull()
        assertSame(error, consumer)
    }
}
