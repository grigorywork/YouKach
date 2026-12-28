package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class RecentVideosTest {
    private fun saved(id: Int) = Transfer("https://vkvideo.ru/video-9_$id", "Видео $id", "auto", 0,
        "mp4", 197L, id = "$id", stage = Stage.FINISHED, uri = "content://media/external/downloads/$id")

    @Test fun audioSurvivesHistoryRestoreAndAppearsBesideSavedVideo() {
        val audio = saved(2).copy(ext = "m4a", selector = AUDIO_SELECTOR)
        val restored = Transfer.restore(audio.json())
        assertEquals(audio, restored)
        assertTrue(restored.isAudio)
        val mp3 = saved(3).copy(ext = "mp3", selector = AUDIO_MP3_SELECTOR)
        assertEquals(mp3, Transfer.restore(mp3.json()))
        assertTrue(mp3.isAudio && mp3.isMp3)
        val paused = audio.copy(id = "4", stage = Stage.PAUSED)
        assertEquals(listOf(mp3, audio, saved(1)), recentVideos(listOf(paused, mp3, restored, saved(1))))
    }

    @Test fun onlyFinishedFilesAppear() {
        val records = Stage.entries.map { saved(it.ordinal + 1).copy(stage = it) }
        assertEquals(listOf(saved(Stage.FINISHED.ordinal + 1)), recentVideos(records))
        assertTrue(recentVideos(emptyList()).isEmpty())
        assertTrue(recentVideos(listOf(saved(1).copy(uri = " "))).isEmpty())
    }

    @Test fun keepsThreeInLibraryOrder() {
        val jobs = (7 downTo 1).map(::saved)
        assertEquals(jobs.take(3), recentVideos(jobs))
        assertEquals(jobs, recentVideos(jobs, true))
        assertEquals(jobs.drop(1).take(3), recentVideos(jobs.drop(1)))
        assertEquals(jobs.take(2), recentVideos(jobs.take(2)))
    }

    @Test fun inlineQueueSkipsWaitingAndFinished() {
        val records = Stage.entries.map { saved(it.ordinal + 1).copy(stage = it) }
        val overview = QueueOverview(records)
        assertEquals(3, overview.count)
        assertEquals(listOf(Stage.FETCHING, Stage.SAVING, Stage.PAUSED), overview.visible.map { it.stage })
        assertEquals(recentVideos(records), overview.recent)
    }

    @Test fun overviewReadsEachRowOnceAndIncludesOnlyThreePlayableFiles() {
        val records = List(50_000) { saved(it).copy(stage = Stage.WAIT) } +
            listOf(saved(50_001).copy(uri = " "), saved(50_002).copy(ext = "mp3"), saved(50_003),
                saved(50_004).copy(ext = "m4a"), saved(50_005))
        var reads = 0
        val snapshot = object : AbstractList<Transfer>() {
            override val size = records.size
            override fun get(index: Int): Transfer = records[index].also { reads++ }
        }
        val overview = QueueOverview(snapshot)
        assertSame(snapshot, overview.jobs)
        assertEquals(50_000, overview.count)
        assertEquals(recentVideos(records), overview.recent)
        assertEquals(records.size, reads)
    }

    @Test fun compactListStopsReadingAfterThreeSavedFiles() {
        val jobs = object : AbstractList<Transfer>() {
            override val size = 50_000
            override fun get(index: Int): Transfer {
                check(index < 3)
                return saved(index)
            }
        }
        assertEquals((0..2).map(::saved), recentVideos(jobs))
    }

    @Test fun acceptsSpeedChangesAtSameByteOffset() {
        val reader = ProgressReader(saved(1))
        val row = "YKBYTES|downloading|v|1000|4000|NA|"
        assertEquals("2 КБ/с", reader.accept(row + "2000")!!.speedLabel)
        assertNull(reader.accept(row + "2000"))
        assertEquals("1 КБ/с", reader.accept(row + "1000")!!.speedLabel)
        assertNull(reader.accept(row + "NA")!!.speedLabel)
    }

    @Test fun speedIsPerFileAndHiddenWhenFinishedOrUnknown() {
        val reader = ProgressReader(saved(1))
        val row = reader.accept("YKBYTES|downloading|v|84000000|120000000|NA|8400000")!!
        assertEquals("8,4 МБ/с", row.speedLabel)
        assertEquals("84 МБ из 120 МБ", row.sizeLabel)
        assertEquals(70, row.percent)
        assertNull(reader.accept("YKBYTES|downloading|v|86000000|120000000|NA|NA")!!.speedLabel)
        assertNull(reader.accept("YKBYTES|finished|v|120000000|120000000|NA|2000")!!.speedLabel)
        assertNull(reader.accept("YKBYTES|downloading|v|1|10|NA|-10"))
    }

    @Test fun ignoresLongUnfinishedPrefix() {
        val jobs = List(20_000) { saved(it).copy(stage = Stage.WAIT) } + saved(20_001)
        assertEquals(listOf(saved(20_001)), recentVideos(jobs))
    }
}
