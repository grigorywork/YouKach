package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SafetyTest {
    @Test fun keepShareParametersOnlyWhileTheyAreNeededToRetry() {
        for (link in listOf("https://vkvideo.ru/video-100_10?list=ln-fixture",
            "https://vk.com/video_ext.php?oid=-1&id=20&hash=fixture",
            "https://disk.yandex.ru/d/fixture", "https://yadi.sk/i/fixture", "https://disk.yandex.ru/public?hash=fixture12")) {
            val transfer = Transfer(link, "Тест", "auto", 0, "mp4", 1L)
            for (stage in listOf(Stage.PAUSED, Stage.FAILED, Stage.CANCELED)) {
                assertEquals(link, Transfer.restore(transfer.copy(stage=stage).json()).url)
            }
            val saved = transfer.copy(stage=Stage.FINISHED, uri="content://downloads/1").json()
            assertFalse(saved.toString().contains("fixture"))
            assertEquals(platformName(link), platformName(Transfer.restore(saved).url))
        }
    }

    @Test fun onlyRequestSmallImagesFromTrustedHttpsOrigins() {
        val address = "https://i.ytimg.com/vi/thumbnail.jpg"
        assertEquals(address, VideoSites.coverUrl(address)?.toString())
        for (url in listOf("http://i.ytimg.com/a", "https://i.ytimg.com:443/a", "https://test@i.ytimg.com/a",
            "https://i.ytimg.com.other.test/a", "file:///a", "$address#fragment", address + "x".repeat(8192))) {
            assertNull(VideoSites.coverUrl(url))
        }
        val maximum = VideoSites.MAX_COVER_BYTES.toLong()
        assertTrue(VideoSites.acceptsCover(-1L, null))
        assertTrue(VideoSites.acceptsCover(maximum, "Image/WebP; charset=utf-8"))
        assertFalse(VideoSites.acceptsCover(maximum + 1, "image/jpeg"))
        assertFalse(VideoSites.acceptsCover(50L, "text/html"))
        assertFalse(VideoSites.acceptsCover(0L, null))
    }

    @Test fun doNotExposeMediaLinksInTitlesOrFilenames() {
        val url = Links.WATCH + "abcdefghijk"
        val link = "HTTPS://example.test/clip?token=fixture"
        val video = parseVideo(url, """{"description":"$link","url":"https://example.test/a.mp4","ext":"mp4"}""")
        assertEquals("Видео из YouTube", video.title)
        val label = parseEntry("""{"id":"abcdefghijk","title":"Ролик $link"}""")!!.second.title
        assertEquals("Ролик", label)
        assertEquals(label, cleanName(label))
        assertEquals("Тест", displayTitle("Тест ht\u202Etps://example.test?token=fixture"))
    }

    @Test fun onlyOneVideoAndOptionalAudioId() {
        for (s in listOf("auto", "best", "137+140", "html5-video-high+html5-audio-high", "audio_1.2"))
            assertTrue(s, validSelection(s))
        for (s in listOf("", " ", "-x", "137+", "+17", "webm+opus+22", "a,b", "abc/def", "a b", "a".repeat(121)))
            assertFalse(s, validSelection(s))
    }

    @Test fun recheckTaskBeforePassingItToTheEngine() {
        val task = Transfer(Links.WATCH + "abcdefghijk", "Тест", "137+140", 1080, "mp4", 1)
        for (entry in listOf(task.copy(selector=""), task.copy(selector="x,y"), task.copy(ext="zip"),
                task.copy(url="http://example.test/"), task.copy(url="file:///video.mp4"))) {
            assertThrows(IllegalArgumentException::class.java) {
                DownloadRequests.download(entry, File("."), null)
            }
        }
    }

    @Test fun titleCannotMaskFileSuffixOrCreateExtraLines() {
        val text = "Клип\u202e\u0000\u200e\u2066 за день\nвторая строка"
        assertEquals("Клип за день",displayTitle(text))
        assertEquals("Клип за день",cleanName(displayTitle(text)))
        assertEquals("x".repeat(179),displayTitle("x".repeat(179)+"🎥"))
        assertEquals("Тест",displayTitle("Тест\rостаток"))
    }

    @Test fun catalogAndSingleVideoTreatTitlesEqually() {
        val title = "Ролик\\u202e 1"
        val video = parseVideo(Links.WATCH+"abcdefghijk",
            """{"title":"$title","url":"https://example.test/watch.mp4","ext":"mp4"}""")
        val item = parseEntry("""{"id":"abcdefghijk","title":"$title","playlist_title":"$title"}""")!!
        assertEquals("Ролик 1",video.title)
        assertEquals(video.title,item.first)
        assertEquals(video.title,item.second.title)
    }

    @Test fun trackingAndCredentialsAreNotKeptInCanonicalUrl() {
        val short = "youtu.be/abcdefghijk"
        assertEquals(Links.WATCH+"abcdefghijk",Links.extract("https://$short?si=example&utm_source=sample"))
        assertNull(Links.extract("https://demo:password@$short"))
        assertNull(Links.extract("https://youtu.be:88/abcdefghijk"))
        assertNull(Links.extract("https://example.test/?ref=$short"))
    }
}
