package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class StreamingMediaTest {
    private val url = Links.WATCH + "qa100000001"

    @Test fun nestedFieldsNeverBecomeTracksOrTitles() {
        val video = parseVideo(url, """{"http_headers":{"title":"ignore"},"description":"Movie","duration":12.7,
            "formats":[null,[{"format_id":"fake"}],{"format_id":"x","ext":"mp4","width":720.0,
            "height":1280,"filesize":{"filesize":100},"filesize_approx":81,"fragments":[{"filesize":45}]}]}""")
        assertEquals("Movie", video.title)
        assertEquals(12, video.seconds)
        assertEquals(Option("x",720,"mp4",81,false,true),video.options.single())
    }

    @Test fun lastEquivalentTrackWinsAndExactBytesOverrideEstimate() {
        val video = parseVideo(url, """{"formats":[
            {"format_id":"prev","ext":"mp4","acodec":"none","height":480},
            {"format_id":"last","ext":"mp4","acodec":"none","height":480,"filesize":123,"filesize_approx":40},
            {"format_id":"a","ext":"m4a","vcodec":"none","filesize_approx":20},
            {"format_id":"locked","ext":"mp4","height":1080,"has_drm":"TRUE"}]}""")
        assertEquals(Option("last+a",480,"mp4",143,false), video.options.single())
    }

    @Test fun emptyFormatsUseDirectFile() {
        val video = parseVideo(url, """{"description":"desc","formats":[],"url":"https://example.test/a",
            "title":"Direct","ext":"webm","filesize":76}""")
        assertEquals("Direct",video.title)
        assertEquals(Option("best",0,"webm",76,false),video.options.single())
    }

    @Test fun combinedSizeCannotOverflow() {
        val video = parseVideo(url, """{"formats":[
            {"format_id":"v","ext":"mp4","acodec":"none","filesize":9223372036854775807},
            {"format_id":"a","ext":"m4a","vcodec":"none","filesize":10}]}""")
        assertEquals(0L, video.options.single().bytes)
    }

    @Test fun invalidInputNeverLeaksMetadataOrReturnsPartialData() {
        for (text in listOf("", "[]", """{"formats":[{"format_id":"x","ext":"mp4"}""",
            """{"title":"hidden","formats":[{"format_id":""", """{"title":"hidden"} {}""",
            """{"formats":[{"ext":"mp4","format_id":"x"}],"entries":[]}""")) {
            val error = assertThrows(UserProblem::class.java) { parseVideo(url,text) }
            assertFalse(error.message.orEmpty().contains("hidden"))
        }
    }

    @Test fun selectorsContainAtMostTwoSafeIds() {
        val id = "a".repeat(120)
        for (v in listOf(id,"$id+$id","0+_a.1-x","f.1")) assertTrue(v, validSelection(v))
        for (v in listOf(id+"a","$id+","-v","v+.2","é","a+b+c","a++b","v\n","v+a/b"))
            assertFalse(v, validSelection(v))
    }
}
