package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class SharingAndFolderTest {
    private val tree = "content://documents/tree/test"
    private val url = "https://vkvideo.ru/video-100_20"

    @Test fun folderLabelsCannotInsertControlCharactersOrExtraLines() {
        assertEquals("Кино", folderLabel(" Ки\u202Eно\nдругая папка"))
        assertEquals("Выбранная папка", folderLabel("\u2066\t"))
        assertEquals("a".repeat(99), folderLabel("a".repeat(99) + "\uD83C\uDFAC"))
    }

    @Test fun onlyEmptyDocumentsAreEligibleForWritingAndRollback() {
        val id = "opaque:folder/item"
        assertTrue(isNewDocument(id, id, "video/mp4", 0L))
        assertTrue(isNewDocument(id, id, "application/octet-stream", null))
        assertTrue(isNewDocument(id, id, "audio/mpeg", -1L))
        assertFalse(isNewDocument(id, id, "vnd.android.document/directory", 0L))
        assertFalse(isNewDocument(id, "other", "video/mp4", 0L))
        assertFalse(isNewDocument(id, id, null, 0L))
        assertFalse(isNewDocument(id, id, "video/mp4", 1L))
    }

    @Test fun firstPasteSelectsUrlAndIgnoresSurroundingText() {
        assertEquals(url, Links.firstPasted(sequenceOf(null, "подпись", "Смотри\n«$url»\u200B"))?.original)
        assertNull(Links.firstPasted(sequenceOf("письмо", "content://provider/document/7")))
        assertNull(Links.firstPasted(sequenceOf("https://example.com/abc")))
        assertEquals(url, Links.firstPasted(sequenceOf("Ссылка \u2066$url\u2069"))?.original)
    }

    @Test fun pastePreservesPlaylistChoice() {
        val link = "https://youtu.be/BaW_jenozKc?list=PLabcdefghij"
        val pasted = requireNotNull(Links.firstPasted(sequenceOf("Ссылка ($link).")))
        assertEquals(link, pasted.original)
        assertEquals("https://www.youtube.com/playlist?list=PLabcdefghij", pasted.playlist)
    }

    @Test fun protectCoverRequests() {
        assertTrue(VideoSites.coverHost("i.ytimg.com"))
        assertTrue(VideoSites.coverHost("static.rutube.ru"))
        assertTrue(VideoSites.coverHost("sun5.userapi.com"))
        assertFalse(VideoSites.coverHost("malicioususerapi.com"))
        assertFalse(VideoSites.coverHost("rutube.ru.other.test"))
        assertFalse(VideoSites.coverHost("127.0.0.1"))
    }

    @Test fun queuedItemsKeepDestinationEvenAfterRecovery() {
        val task = Entry(url, "Ролик", 30).task(720, tree)
        val restored = Transfer.restore(task.json())
        assertEquals(tree, restored.folder)
        assertEquals(Stage.FAILED, restored.stage)
        val history = task.copy(stage = Stage.FINISHED, uri = "content://documents/video/1")
        assertEquals(history, Transfer.restore(history.json()))
        val oldJson = history.json().apply { remove("folder") }
        assertEquals("", Transfer.restore(oldJson).folder)
        assertEquals("", Entry(url, "Ролик", 30).task(720).folder)
    }

    @Test fun mailRuSupportsProgressiveMp4() {
        val item = parseVideo("https://my.mail.ru/video/embed/123", """{"formats":[
            {"format_id":"360p","ext":"mp4","height":360},{"format_id":"720p","ext":"mp4","height":720}]}""")
        assertEquals("Mail.ru", item.platform)
        assertEquals(listOf(720,360), item.options.map { it.quality })
        assertFalse(item.options.first().silent)
    }

    @Test fun okCombinesMp3WithVideo() {
        val item = parseVideo("https://ok.ru/video/1234", """{"formats":[
            {"format_id":"html5-audio-high","acodec":"mp3","vcodec":"none","ext":"mp3"},
            {"format_id":"html5-video-high","acodec":"none","vcodec":null,"ext":"mp4"}]}""")
        val option = item.options.single()
        assertFalse(option.silent)
        assertEquals("html5-video-high+html5-audio-high", option.selector)
        assertEquals("mkv", option.ext)
    }

    @Test fun directFormatsWithNoArray() {
        val clip = parseVideo(url, """{"url":"https://example.test/clip.mp4","ext":"mp4","height":720,"vcodec":"h264"}""")
        assertEquals(720, clip.options.single().quality)
        assertEquals("best",clip.options.single().selector)
    }

    @Test fun directDrmAndAudioOnlyAreRejected() {
        for (extra in listOf("\"vcodec\":\"none\"", "\"has_drm\":true")) {
            assertThrows(UserProblem::class.java) {
                parseVideo(url, """{"url":"https://example.test/data","ext":"mp4",$extra}""")
            }
        }
    }
}
