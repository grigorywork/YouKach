package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import org.json.JSONObject

class ResumeTest {
    @get:Rule val folder = TemporaryFolder()
    private val job = Transfer(Links.WATCH+"abcdefghijk","Видео","auto",4320,"mp4",6_000_000_000,
        stage=Stage.PAUSED, partialBytes=4_355_920_136L)
    private val signature = """YK1|"137+140"|"id"|7680|4320|"avc1"|"aac"|NA|5900000000|100000000|"https+https""""

    @Test fun pausedStateSurvivesProcessRestartWithLargeCounter() {
        assertEquals(job,Transfer.restore(JSONObject(job.json().toString())))
        assertFalse(job.active)
        assertTrue(job.status.contains("4,4 ГБ из 6 ГБ"))
        assertNull(nextPending(listOf(job), emptySet()))
        assertEquals(0,QueueOverview(listOf(job)).count)
        assertEquals(0,Transfer.restore(job.json().apply { remove("partialBytes") }).partialBytes)
    }

    @Test fun clearingHistoryAndAddingAPlaylistRespectPausedJobs() {
        val history = job.copy(id="done", stage=Stage.FINISHED)
        val next = job.copy(id="next", stage=Stage.WAIT)
        assertEquals(listOf(job),removeFromHistory(listOf(history,job),setOf("done",job.id)).first)
        assertTrue(queueAdditions(listOf(job),listOf(next)).isEmpty())
        assertTrue(queueAdditions(listOf(job),listOf(next,next.copy(id="another"))).isEmpty())
        assertEquals(listOf(job,next,history),displayOrder(listOf(history,job,next)))
    }

    @Test fun refreshPinsBothTracksAndDoesNotEvictOldData() {
        val dir = folder.root
        File(dir,Resume.FILE).writeText(signature+"\n")
        val media = File(dir,"clip.f137.mp4.part").apply {
            writeBytes(ByteArray(4096))
            check(setLastModified(System.currentTimeMillis()-72*3600_000L))
        }
        assertEquals(signature,Resume.expected(dir))
        assertEquals(4096L,Resume.bytes(dir))
        assertEquals("137+140",Resume.selector(job,signature))
        Resume.verify(signature,signature)
        assertThrows(UserProblem::class.java) { Resume.verify(signature,signature.replace("4320","1080")) }
        assertEquals(4096L,media.length())
        assertTrue(DownloadRequests.download(job,dir,null,signature).buildCommand().contains("--continue"))
    }

    @Test fun sourceBytesExcludePartialEncoderOutputAndAnnotations() {
        File(folder.root, "clip.resume").writeText(signature)
        File(folder.root, "clip.audio.mp3").writeBytes(ByteArray(8192))
        File(folder.root, "converted.mp3").writeBytes(ByteArray(8192))
        File(folder.root, "clip.info.json").writeText("metadata")
        for (ext in listOf("weba", "mka", "oga", "opus", "ts", "m4v", "mp3", "m4a")) {
            val source = folder.newFile("clip.$ext").apply { writeBytes(ByteArray(4096)) }
            assertEquals(source, AudioSource.complete(folder.root))
            assertEquals(4096L, Resume.bytes(folder.root))
            check(source.setLastModified(source.lastModified() - 10_000))
            assertThrows(UserProblem::class.java) { AudioSource.cached(folder.root) }
            check(source.delete())
        }
    }

    @Test fun unverifiableDownloadIsKept() {
        val dir = folder.root
        val part = File(dir,"clip.mp4.part").apply { writeText("partial") }
        assertThrows(UserProblem::class.java) { Resume.expected(dir) }
        assertEquals("partial",part.readText())
        assertEquals(autoSelector(4320),Resume.selector(job,"YK1|\"bad / id\"|NA"))
    }
}
