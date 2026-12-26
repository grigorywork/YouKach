package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SiteLinksTest {
    private val samples = requireNotNull(javaClass.getResourceAsStream("/video-sites.tsv"))
        .bufferedReader().useLines { lines -> lines.map { it.split('\t') }.toList() }

    @Test fun shareTextRoutesToTheRightService() {
        for ((_, name, canonical, raw) in samples) {
            assertEquals(raw, canonical, Links.extract("Смотри «$raw»!"))
            assertEquals(canonical, Links.extract(canonical))
            assertEquals(raw, name, platformName(canonical))
            assertFalse(Links.collection(canonical))
            assertNull(Links.firstSupported(raw)?.playlist)
        }
    }

    @Test fun singleLinksReachBothEngineRequests() {
        for ((_, _, canonical, raw) in samples) {
            val url = requireNotNull(Links.extract(raw)) { raw }
            val task = Transfer(url, "Test", "hls-720", 720, "mp4", 0)
            for (request in listOf(DownloadRequests.inspect(url), DownloadRequests.download(task, File("."), null))) {
                val command = request.buildCommand()
                assertEquals(canonical, command.last())
                assertTrue("--no-playlist" in command)
                assertFalse("--yes-playlist" in command)
            }
        }
    }

    @Test fun unsupportedUrlsAndLookalikeHostsAreRejected() {
        for (invalid in listOf(
            "https://rutube.ru/video/oops", "https://rutube.ru/channel/100/extra",
            "https://vkvideo.ru/video1_2/file", "https://vkvideo.ru/videos",
            "https://vk.com@evil.org/video1_2", "https://vk.com:8080/video1_2",
            "https://example.com/vkvideo.ru/video1_2", "https://my.mail.ru/mail/user/",
            "https://my.mail.ru/../user/video/test/123.html", "https://mail.ru/inbox",
            "https://ok.ru.evil.org/video/543", "https://ok.ru/group/12", "https://ok.ru/video/a",
            "https://yandex.ru/video/search?text=movie", "https://disk.yandex.ru/d/folder/file",
            "https://dzen.ru/news", "https://dzen.ru/media/foo", "https://vt.tiktok.com/xx/yy",
            "https://vm.tiktok.com.evil.org/XYZ", "https://tiktok.com/@demo/unknown",
            "https://www.tiktok.com/@demo/photo/123", "http://localhost/clip-12_123",
            "https://127.0.0.1/video/1", "file:///tmp/test", "https://www.instagram.com:443/reel/abcde"
        )) assertNull(invalid, Links.extract(invalid))
    }
}
