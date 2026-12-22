package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SafetyTest {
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
