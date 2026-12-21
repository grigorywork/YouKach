package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class ListTest {
    @Test fun collections() {
        val ids=listOf("@sunset","channel/UCZxy321","user/OldName","c/AnOldRoute","@Тест/shorts","playlist?list=PLabcdefghij")
        for (id in ids) {
            val url=Links.extract("Смотри https://www.youtube.com/$id")!!
            assertTrue(Links.collection(url))
            assertEquals(url,Links.extract(url))
        }
    }
    @Test fun linksAreUnambiguous() {
        assertNull(Links.extract("https://youtube.com/@fake%2fother"))
        assertNull(Links.extract("https://youtube.com/playlist?list=../.."))
        assertNull(Links.extract("https://example.org/youtube.com/@fake"))
        assertNull(Links.extract("https://youtube.com/watch?v=12"))
        assertEquals("https://www.instagram.com/p/ABCDEF/", Links.extract("Пост https://www.instagram.com/p/ABCDEF/?utm=test."))
    }
    @Test fun minuteAndHour() {
        assertEquals("00:09",duration(9));assertEquals("12:40",duration(760));assertEquals("1:00:08",duration(3608))
    }
    @Test fun oneMalformedRowDoesNotAbortQueue(){
        val lines=listOf("bad","{","""{"id":"abcdefghijk","title":"OK"}""","""{"id":"abcdefghijk","title":"Repeated"}""","""{"id":"zyxwvutsrqp","title":"More"}""")
        assertEquals(2,lines.mapNotNull(::parseEntry).distinctBy {it.second.url}.size)
    }
    @Test fun audioAndPortrait(){
        val v=parseVideo("https://www.instagram.com/reel/CDUMkliABpa/","""{"formats":[
            {"format_id":"dash-125a","acodec":"mp4a.40.2","vcodec":"none","ext":"m4a"},
            {"format_id":"dash-338v","width":720,"height":1280,"acodec":"none","vcodec":"avc1.4d","ext":"mp4"}]}""")
        assertEquals("dash-338v+dash-125a",v.options.single().selector)
        assertFalse(v.options.single().silent)
    }
}
