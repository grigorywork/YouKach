package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class PlaylistParserTest {
    @Test fun durationAndLabels() {
        val row = """{"id":"abcdefghijk","title":"Зима ☃","duration":12.7,"playlist_title":"Фильмы"}"""
        val (name, entry) = requireNotNull(parseEntry(row))
        assertEquals("Фильмы", name)
        assertEquals("Зима ☃", entry.title)
        assertEquals(12, entry.duration)
        val missing = """{"id":"abcdefghijk","title":null,"duration":null,"playlist_title":null}"""
        assertEquals("YouTube" to Entry(Links.WATCH + "abcdefghijk", "Видео abcdefghijk", 0), parseEntry(missing))
    }

    @Test fun ignoreExtraFieldsAndNeverUseNestedIds() {
        val extra = """"extra":[{"id":"abcdefghijk","title":"Test"}]"""
        assertNull(parseEntry("""{$extra}"""))
        val row = """{$extra,"id":"zyxwvutsrqp","duration":"23","title":"ok"}"""
        val entry = requireNotNull(parseEntry(row)).second
        assertEquals("ok", entry.title)
        assertEquals(23, entry.duration)
        assertEquals(Links.WATCH + "zyxwvutsrqp", entry.url)
    }

    @Test fun invalidJsonDoesNotAffectOtherRows() {
        val row = """{"id":"abcdefghijk"}"""
        for (invalid in listOf(row.dropLast(1), "$row$row", "$row garbage", "{", "[]", "ignored")) {
            assertNull(parseEntry(invalid))
            assertNotNull(parseEntry(row))
        }
    }

    @Test fun unavailableTitlesAndStatesAreFiltered() {
        fun sample(key: String, value: String) = """{"id":"abcdefghijk","$key":"$value"}"""
        for (status in listOf("private", "premium_only", "subscriber_only", "needs_auth"))
            assertNull(parseEntry(sample("availability", status)))
        for (status in listOf("is_live", "is_upcoming", "post_live"))
            assertNull(parseEntry(sample("live_status", status)))
        for (title in listOf("[Deleted video]", "[Private video]"))
            assertNull(parseEntry(sample("title", title)))
        assertNotNull(parseEntry(sample("live_status", "was_live")))
        assertNotNull(parseEntry(sample("availability", "unlisted")))
    }
}
