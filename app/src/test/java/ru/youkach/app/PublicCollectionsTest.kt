package ru.youkach.app

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PublicCollectionsTest {
    private val ok = "https://ok.ru/video/c43719662"
    private val mail = "https://my.mail.ru/corp/hitech/video"
    private val dzen = "https://dzen.ru/playlist/606fd806cc13cb3c58c05cf5"

    @Test fun collectionsAndClipsHaveSeparateRoutes() {
        for (url in listOf(ok, "$mail/725", "$mail/news_hi-tech_mail_ru", dzen)) {
            assertEquals(url, Links.extract("$url/?utm_source=share"))
            assertTrue(url, PublicCollections.handles(url))
            assertTrue(url, Links.isPlaylist(url))
            assertTrue(url, Links.collection(url))
        }
        for (url in listOf("https://ok.ru/video/g56162001158162", "https://ok.ru/group/123/video",
            "https://ok.ru/profile/123/video", mail, "https://my.mail.ru/mail/test/video")) {
            assertEquals(url, Links.extract(url))
            assertFalse(Links.isPlaylist(url))
            assertTrue(Links.collection(url))
        }
        assertEquals(ok, Links.extract("https://m.odnoklassniki.ru/video/c43719662"))
        assertEquals("$mail/725/1652.html", Links.extract("$mail/725/1652.html"))
        assertFalse(Links.collection("$mail/725/1652.html"))
        assertFalse(Links.collection("https://ok.ru/video/1234"))
    }

    @Test fun onlyValidatedSamePlatformClips() {
        for (link in listOf(null, "1234", "//evil.invalid/video/1234", "https://ok.ru@evil.invalid/video/1234",
            "https://evil.invalid@ok.ru/video/1234", "https://ok.ru:443/video/1234", "file://ok.ru/video/1234",
            "/video/c1234", "/group/34/video", "/video/../video/1234", "$mail/725/1652.html",
            "https://rutube.ru/video/fbaaf4092e1f4e3f82091aab12345678/")) {
            assertNull(link, PublicCollections.entryUrl(ok, link))
        }
        assertNull(PublicCollections.entryUrl("$mail/725", "$mail/111/1652.html"))
        assertNull(PublicCollections.entryUrl(mail, "https://my.mail.ru/corp/other/video/725/1652.html"))
        assertEquals("https://ok.ru/video/1234", PublicCollections.entryUrl(ok, "/video/1234?fromTime=5"))
        assertEquals("https://dzen.ru/video/watch/6002240ff8b1af50bb2da5e3",
            PublicCollections.entryUrl(dzen, "/shorts/6002240ff8b1af50bb2da5e3"))
    }

    @Test fun okAlbumReadsSeparateTitleAndFollowsScopedNextPage() = runBlocking {
        val pages = mutableListOf<String>()
        val rows = mutableListOf<String>()
        PublicCollections.collect(ok, { rows.add(it) }) { uri ->
            pages.add(uri)
            if (uri == ok) """
                <h3 class="album-info_name textWrap">Мой альбом</h3>
                <a href="/video/123?st._aid=VideoState_open_album" class="vid-card_overlay-link"></a>
                <a class="video-card_n ellip" href="#" title="Чай &amp; кофе">Чай</a>
                <a href="/video/456?st._aid=related"></a>
                <link rel="next" href="?page=2" />
            """ else """<a href="/video/123"></a><a href="/video/789">Итог</a>"""
        }
        assertEquals(listOf(ok, "$ok?page=2"), pages)
        val entries = rows.map { checkNotNull(parseEntry(it, ok)) }
        assertEquals(listOf("https://ok.ru/video/123", "https://ok.ru/video/789"), entries.map { it.second.url })
        assertEquals("Мой альбом", entries.first().first)
        assertEquals("Чай & кофе", entries.first().second.title)
    }

    @Test fun mailProfileReadsOnlyPublishedAlbumItems() = runBlocking {
        val rows = mutableListOf<String>()
        PublicCollections.collect("$mail/725", { rows.add(it) }) {
            """
                <script type="text/plain" class="sp-video__page-config">
                {"albums":{"items":[]},"videos":{"items":[
                    {"Title":"Тест","UrlHtml":"$mail/725/1652.html","Empty":""},
                    {"UrlHtml":"$mail/725/1653.html","Empty":true},
                    {"UrlHtml":"$mail/111/1654.html"},
                    {"UrlHtml":"https://ok.ru/video/1234"}
                ],"offset":4}}
                </script><h1 class="sp-video__user__title">Камеры</h1>
            """
        }
        val record = JSONObject(rows.single())
        assertEquals("$mail/725/1652.html", record.getString("url"))
        assertEquals("Тест", record.getString("title"))
        assertEquals("Камеры", record.getString("playlist_title"))
    }

    @Test fun noSilentTruncationOrOffSitePagination() = runBlocking {
        for (next in listOf("""<a rel="next" href="https://evil.invalid/video/c43719662?page=2">""",
            """<a rel="next" href="/video/c111?page=2">""", """<a class="js-show-more" href="#">""")) {
            val rows = mutableListOf<String>()
            var pages = 0
            val result = runCatching {
                PublicCollections.collect(ok, { rows.add(it) }) {
                    pages++
                    """<a href="/video/123">Видео</a>""" + next
                }
            }
            assertTrue(result.exceptionOrNull() is UserProblem)
            assertEquals(1, pages)
            assertEquals(1, rows.size)
        }
    }

    @Test fun unsupportedSourcesDoNotFetchAndEmptyPagesFailVisibly() = runBlocking {
        for (url in listOf("$ok/../video/c123", "$ok?back=https://example.com", "https://ok.ru/video/123",
            "https://my.mail.ru/login/evil/video", "https://yandex.ru/video/favs/", "https://dzen.ru/news")) {
            var calls = 0
            val failure = runCatching { PublicCollections.collect(url, {}) { calls++; "" } }.exceptionOrNull()
            assertTrue(failure is UserProblem)
            assertEquals(0, calls)
        }
        val error = runCatching { PublicCollections.collect(dzen, {}) { "<h1>Войти</h1>" } }.exceptionOrNull()
        assertTrue(error is UserProblem)
    }
}
