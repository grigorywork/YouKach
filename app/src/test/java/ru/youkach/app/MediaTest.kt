package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class MediaTest {
    private val id="BaW_jenozKc"
    private val url="https://www.youtube.com/watch?v=$id"
    private val data="""{"title":"Test","duration":12.7,"formats":[
        {"format_id":"140","acodec":"mp4a","vcodec":"none","filesize":100,"ext":"m4a"},
        {"format_id":"248","ext":"webm","vcodec":"vp9","acodec":"none","height":1080},
        {"format_id":"137","ext":"mp4","vcodec":"avc1","acodec":"none","height":1080,"filesize":900},
        {"format_id":"22","ext":"mp4","vcodec":"avc1","acodec":"mp4a","height":720},
        {"format_id":"42","has_drm":true,"height":2160,"ext":"mp4"}]}"""
    @Test fun share() { assertEquals(url,Links.extract("Ролик https://youtu.be/$id?si=XYZ.")) }
    @Test fun shorts() { assertEquals(url,Links.extract("https://m.youtube.com/shorts/$id")) }
    @Test fun oneOrList() {
        val link="$url&list=PLabcdefghij"
        assertEquals(url,Links.extract(link))
        assertEquals("https://www.youtube.com/playlist?list=PLabcdefghij",Links.firstSupported(link)?.playlist)
    }
    @Test fun instagram() {
        assertEquals("https://www.instagram.com/reel/Chunk8-jurw/",Links.extract("instagram.com/shareuser/reel/Chunk8-jurw/?utm=123"))
        assertEquals("https://www.instagram.com/p/aye83DjauH/",Links.extract("https://instagram.com/p/aye83DjauH/"))
    }
    @Test fun channels() {
        listOf("@demo.videos","@demo-videos/shorts","c/SomeOne","user/Channel","channel/UCtest123/videos","@Тест").forEach {
            val x=Links.extract("https://youtube.com/$it?si=a")!!
            assertTrue(Links.collection(x));assertEquals(x,Links.extract(x))
        }
    }
    @Test fun invalidInput() {
        listOf("https://youtube.com.invalid/watch?v=$id","https://user@youtube.com/watch?v=$id",
            "https://not-youtu.be/$id","https://youtube.com:90/watch?v=$id","https://youtube.com/@fake/other",
            "https://instagram.com/accounts/","https://youtube.com/channel/..","https://youtube.com/@x%2Fy",
            "file:///data/example","http://localhost:3000","https://www.youtube.com/playlist?list=-").forEach { assertNull(it,Links.extract(it)) }
    }
    @Test fun parseAndMerge() {
        val video=parseVideo(url,data)
        assertEquals(2,video.options.size)
        assertEquals(12,video.seconds)
        assertEquals("137+140",video.preferred(0).selector)
        assertEquals(1000L,video.preferred(0).bytes)
        assertEquals("22",video.preferred(720).selector)
        assertFalse(video.options.first().silent)
    }
    @Test fun portraitSilent() {
        val v=parseVideo(url,"""{"formats":[{"format_id":"a","ext":"mp4","width":720,"height":1280,"acodec":"none"}]}""")
        assertTrue(v.options.single().silent);assertEquals(720,v.options.single().quality)
    }
    @Test(expected=UserProblem::class) fun carousel() { parseVideo(url,"""{"entries":[]}""") }
    @Test(expected=UserProblem::class) fun missingVideo() { parseVideo(url,"""{"formats":[]}""") }
    @Test(expected=UserProblem::class) fun live() { parseVideo(url,"""{"is_live":true}""") }
    @Test fun safeNames() {
        assertEquals("YouKach",cleanName("../.."))
        assertEquals("a b c",cleanName("a/b:c"));assertTrue(cleanName("🚀".repeat(90)).toByteArray().size < 200)
    }
    @Test fun failures() {
        assertTrue(userError(Exception("login")).contains("вход"))
        assertFalse(userError(Exception("403 https://example.com?token=123")).contains("token"))
    }
    @Test fun statusCodesAreNotInferredFromVideoIdsOrFileNames() {
        for (detail in listOf("video-123403_429", "id=140404111", "VIDEO-10403_2", "429.mp4", "4037")) {
            assertNull(httpStatus(detail))
            assertTrue(userError(Exception("network timeout $detail")).contains("соединения"))
        }
        assertTrue(userError(Exception("HTTP Error 401")).contains("вход"))
        assertTrue(userError(Exception("HTTP/1.1 403")).contains("отклонила"))
        assertTrue(userError(Exception("HTTP 404")).contains("недоступно"))
        assertTrue(userError(Exception("failed: 429")).contains("запросов"))
        assertTrue(userError(Exception("network", Exception("429 Too Many Requests"))).contains("запросов"))
    }
    @Test fun restored() {
        val t=Transfer(url,"Test","22",720,"mp4",100)
        assertEquals(Stage.FAILED,Transfer.restore(t.json()).stage)
        val finished=t.copy(stage=Stage.FINISHED,uri="content://downloads/abc")
        assertEquals(finished,Transfer.restore(finished.json()))
    }
    @Test fun collectionRows() {
        assertEquals(url,parseEntry("""{"id":"$id","title":"Video","duration":10}""")!!.second.url)
        assertNull(parseEntry("""{"id":"$id","availability":"private"}"""))
        assertNull(parseEntry("""{"id":"$id","live_status":"is_live"}"""))
        assertNull(parseEntry("""{"id":"../../danger"}"""))
    }
    @Test fun selectors() {
        assertFalse(autoSelector(0).contains("height"))
        assertTrue(autoSelector(720).split("/").all {
            "height<=720" in it || "[aspect_ratio<1][width<=720]" in it
        })
    }
}
