package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LinkQualityTest {
    private val id = "BaW_jenozKc"
    private val video = "https://www.youtube.com/watch?v=$id"
    private val list = "https://www.youtube.com/playlist?list=PLabcdefghij"
    @Test fun listBelongsToTheFirstSupportedLink() {
        val link = "Сайт https://example.org/a и ролик (https://youtu.be/$id?si=abc&list=PLabcdefghij)."
        assertEquals(video, Links.extract(link))
        assertEquals(list, Links.firstSupported(link)?.playlist)
        assertNull(Links.firstSupported("https://instagram.com/reel/ABCDE/ $list")?.playlist)
        assertNull(Links.firstSupported("$video $list")?.playlist)
    }
    @Test fun trackingDoesNotChangeTheShortsIdentity() {
        assertEquals(video, Links.extract("https://youtube.com/shorts/$id?is=example123"))
        assertEquals(video, Links.extract("«https://youtube.com/shorts/$id»"))
        assertEquals(video, Links.extract("https://www.youtube.com/watch?si=abcd&v=$id#time"))
    }
    @Test fun retiredOrNonVideoRowsAreUnavailable() {
        assertNull(parseEntry("""{"id":"$id","availability":"needs_auth"}"""))
        assertNull(parseEntry("""{"id":"$id","title":"[Deleted video]"}"""))
        assertNull(parseEntry("""{"id":"$id","live_status":"is_upcoming"}"""))
        assertNull(parseEntry("""{"id":"$id","live_status":"post_live"}"""))
    }
    @Test fun preventSilentQualityFallbackIfAudioExists() {
        val clip = parseVideo(video, """{"formats":[
            {"format_id":"low","ext":"mp4","width":360,"height":640,"acodec":"mp4a"},
            {"format_id":"high","ext":"mp4","width":1080,"height":1920,"acodec":"none"}]}""")
        assertEquals("low", clip.options.single().selector)
    }
    @Test fun limitsApplyToTheShortSide() {
        val clip = parseVideo(video, """{"formats":[
           {"format_id":"A","width":720,"height":1280,"ext":"mp4","acodec":"mp4a"},
           {"format_id":"B","width":1080,"height":1920,"ext":"mp4","acodec":"mp4a"}]}""")
        assertEquals("A",clip.preferred(720).selector)
        assertTrue("width<=720" in autoSelector(720))
        assertTrue("height<=720" in autoSelector(720))
    }
    @Test fun realSelectorFixture() {
        val output = File("build/qa")
        output.mkdirs()
        val selector = autoSelector(720)
        assertTrue(selector.startsWith("bv[ext=mp4]"))
        File(output, "selector-720.txt").writeText(selector)
    }
}
