package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class LinkParsingTest {
    private val video = "qa100000001"
    private val playlist = "PLqa100000001"
    private val base = "https://www.youtube.com/watch?"
    private val canonical = Links.WATCH + video

    @Test fun firstRawParameterWinsAndEncodedValuesStayIntact() {
        val url = "${base}x=v=bad&&v=$video&v=qa200000002&playlist=ignore&list=$playlist&list=PLqa200000002"
        val parsed = requireNotNull(Links.firstSupported("Вот ($url)."))
        assertEquals(url,parsed.original)
        assertEquals(canonical,parsed.canonical)
        assertEquals("https://www.youtube.com/playlist?list=$playlist",parsed.playlist)
        for (query in listOf("v=&v=$video","V=$video","q=foo%26v=$video","x=v=$video","v%3D$video"))
            assertNull(query, Links.extract(base+query))
    }

    @Test fun discardControlsBeforeLookingForList() {
        val text = "Смотреть $canonical&li\u202Est=$playlist"
        assertEquals("https://www.youtube.com/playlist?list=$playlist",Links.firstSupported(text)?.playlist)
        assertEquals(canonical,Links.extract(text))
    }

    @Test fun noQueryOrHostLeakBetweenCandidates() {
        val link = Links.firstSupported("https://example.test/x?list=$playlist $canonical")
        assertEquals(canonical,link?.canonical)
        assertNull(link?.playlist)
        assertNull(Links.firstSupported(" ".repeat(Links.INPUT_LIMIT)+canonical))
        assertNull(Links.extract("https://user@youtube.com/watch?v=$video"))
        assertNull(Links.extract("https://youtube.com:7000/watch?v=$video"))
    }

    @Test fun unicodeSpacesAndQuotesAreDelimiters() {
        for (c in " \t\r\n\u00A0\u1680\u2000\u2007\u200B\u2028\u2029\u202F\u205F\u3000«»“”<>\"'") {
            assertEquals(canonical,Links.extract("https://example.test/a$c$canonical${c}end"))
        }
        assertNull(Links.extract("https://example.test/a?ref=$canonical"))
        assertNull(Links.extract("https:// youtube.com/"))
        assertEquals(canonical,Links.extract("http:// $canonical"))
    }
}
