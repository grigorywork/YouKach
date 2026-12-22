package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ProgressTest {
    private val video = Transfer(Links.WATCH+"abcdefghijk", "Тест", "18", 360, "mp4", 0)

    @Test fun smallLargeAndRounding() {
        assertEquals("0 Б", byteLabel(0))
        assertEquals("895 Б", byteLabel(895))
        assertEquals("150 КБ", byteLabel(150000))
        assertEquals("1 МБ", byteLabel(999999))
        assertEquals("24,6 МБ", byteLabel(24_555_555))
        assertEquals("4,3 ГБ", byteLabel(4_333_333_333L))
        assertEquals("9,2 ЭБ", byteLabel(Long.MAX_VALUE))
    }

    @Test fun singleTrackAndSamePercentStillChangesBytes() {
        val reader = ProgressReader(video)
        assertEquals(0, reader.accept("YKPLAN|1|108000000|NA")!!.percent)
        val a = reader.accept("YKBYTES|downloading|18|24600000|108000000|NA")!!
        assertEquals("24,6 МБ из 108 МБ · 22%", a.label)
        val b = reader.accept("YKBYTES|downloading|18|24700000|108000000|NA")!!
        assertEquals(a.percent, b.percent)
        assertNotEquals(a, b)
        assertNull(reader.accept("YKBYTES|downloading|18|24700000|108000000|NA"))
        assertEquals(100,reader.accept("YKBYTES|finished|18|108000000|108000000|NA")!!.percent)
    }

    @Test fun twoTracksDoNotResetAtAudio() {
        val reader = ProgressReader(video.copy(selector="v+a",bytes=12000))
        reader.accept("YKPLAN|2|12000|NA")
        val first = reader.accept("YKBYTES|finished|v|9000|9000|NA")!!
        assertEquals(75, first.percent)
        val next = reader.accept("YKBYTES|downloading|a|1500|3000|NA")!!
        assertEquals(10500L, next.downloaded)
        assertEquals(12000L, next.total)
        assertEquals(87, next.percent)
        val merged = reader.accept("YKBYTES|finished|a|3000|3000|NA")!!
        assertEquals(12000L,merged.downloaded)
        assertTrue(merged.merging)
    }

    @Test fun playlistDoesNotAdvertiseVideoOnlyTotal() {
        val reader = ProgressReader(video.copy(selector="auto"))
        reader.accept("YKPLAN|2|NA|NA")
        val first = reader.accept("YKBYTES|finished|137|5000|5000|NA")!!
        assertEquals(-1,first.percent)
        assertEquals("Скачано 5 КБ · размер неизвестен",first.label)
        val audio = reader.accept("YKBYTES|downloading|140|1500|2000|NA")!!
        assertEquals(6500L, audio.downloaded)
        assertEquals(7000L,audio.total)
    }

    @Test fun estimatesAreMarkedAndCorrected() {
        val reader = ProgressReader(video)
        reader.accept("YKPLAN|1|NA|1250.4")
        assertTrue(reader.accept("YKBYTES|downloading|v|700|NA|NA")!!.label.contains("≈"))
        assertEquals(-1,reader.accept("YKBYTES|downloading|v|1400|NA|1250")!!.percent)
        val last = reader.accept("YKBYTES|downloading|v|1500|1800|NA")!!
        assertFalse(last.estimated)
        assertEquals(1800L,last.total)
    }

    @Test fun ignoresDiagnosticsAndWrongNumbers() {
        val reader = ProgressReader(video)
        for (line in listOf("[download] 100.0%", "YKPLAN|9|NA|NA", "YKBYTES|junk",
            "YKBYTES|downloading|a|-1|10|NA", "YKBYTES|downloading|a|9223372036854775807|10|NA",
            "YKBYTES|downloading|a|10|10|NA|extra", "YKBYTES|" + "9".repeat(500)))
            assertNull(line, reader.accept(line))
    }

    @Test fun downloadIncludesBothTemplatesAndNoUrlInProgress() {
        val req = DownloadRequests.download(video, File("."), null)
        assertEquals(ProgressReader.PLAN, req.getOption("--print"))
        assertEquals(ProgressReader.BYTES, req.getOption("--progress-template"))
        assertFalse(ProgressReader.BYTES.contains("url"))
        assertTrue(req.hasOption("--no-simulate"))
        assertEquals("0.4", req.getOption("--progress-delta"))
    }
}
