package ru.youkach.app

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StorageTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun pendingNamesAreUniqueAcrossWorkersAndReleasedAfterFailure() {
        val names = PendingNames()
        val ready = java.util.concurrent.CyclicBarrier(2)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val namesUsed = List(2) { workers.submit<String> {
                names.use("Эпизод.1.mp4") {
                    ready.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    it
                }
            } }.map { it.get() }
            assertEquals(setOf("Эпизод.1.mp4", "Эпизод.1 (1).mp4"), namesUsed.toSet())
        } finally { workers.shutdownNow() }
        assertThrows(java.io.IOException::class.java) {
            names.use("Эпизод.1.mp4") { throw java.io.IOException() }
        }
        names.use("Эпизод.1.mp4") { first ->
            assertEquals("Эпизод.1.mp4", first)
            names.use("эпизод.1.mp4") { assertEquals("эпизод.1 (1).mp4", it) }
            names.use("Эпизод.1.m4a") { assertEquals("Эпизод.1.m4a", it) }
        }
    }

    @Test fun audioUsesOneDirectoryWhenTwoWorkersStartTogether() {
        val downloads = folder.newFolder("Download")
        val pool = Executors.newFixedThreadPool(2)
        try {
            val saved = (1..2).map { number -> pool.submit<File> {
                val destination = legacyDirectory(downloads, audio = true)
                val temp = File.createTempFile("clip", ".part", destination).apply { writeText("$number") }
                publishLegacy(temp, destination, "Запись", "m4a")
            } }.map { it.get() }
            val root = legacyDirectory(downloads, audio = false)
            assertEquals(File(downloads, "YouKach"), root)
            assertEquals(setOf(File(root, "Аудио")), saved.map { it.parentFile }.toSet())
            assertEquals(setOf("1", "2"), saved.map { it.readText() }.toSet())
            assertEquals(1, root.listFiles()!!.size)
        } finally { pool.shutdownNow() }
    }

    @Test fun audioDoesNotOverwriteConflictingFileOrFollowDirectoryLink() {
        val downloads = folder.newFolder("Download")
        val root = legacyDirectory(downloads, audio = false)
        val conflict = File(root, "Аудио").apply { writeText("keep") }
        assertThrows(UserProblem::class.java) { legacyDirectory(downloads, audio = true) }
        assertEquals("keep", conflict.readText())
        assertTrue(conflict.delete())
        val outside = folder.newFolder("elsewhere")
        Files.createSymbolicLink(conflict.toPath(), outside.toPath())
        assertThrows(UserProblem::class.java) { legacyDirectory(downloads, audio = true) }
        assertTrue(outside.listFiles()!!.isEmpty())
    }

    @Test fun oldAudioUrisRemainValidButOnlyAudioCanUseTheNewFolder() {
        val audio = Transfer("url", "Запись", AUDIO_SELECTOR, 0, "m4a", 9L)
        val video = audio.copy(ext = "mp4", selector = "auto")
        assertEquals("Download/YouKach/Аудио", mediaFolder("Download", audio = true))
        assertEquals("Download/YouKach", mediaFolder("Download", audio = false))
        assertTrue(audio.matchesMediaFolder("Download", "Download/YouKach/Аудио/"))
        assertTrue(audio.matchesMediaFolder("Download", "Download/YouKach"))
        assertTrue(video.matchesMediaFolder("Download", "Download/YouKach/"))
        assertFalse(video.matchesMediaFolder("Download", "Download/YouKach/Аудио"))
        assertFalse(audio.matchesMediaFolder("Download", "Download/YouKach/Аудио/extra"))
        assertFalse(audio.matchesMediaFolder("Download", "Download/Elsewhere/Аудио"))
        assertTrue(audio.matchesLegacyPath(listOf("videos", "Аудио", "track.m4a")))
        assertTrue(audio.matchesLegacyPath(listOf("videos", "track.m4a")))
        assertTrue(video.matchesLegacyPath(listOf("videos", "clip.mp4")))
        assertFalse(video.matchesLegacyPath(listOf("videos", "Аудио", "clip.mp4")))
        assertFalse(audio.matchesLegacyPath(listOf("videos", "other", "track.m4a")))
        assertFalse(audio.matchesLegacyPath(listOf("videos", "Аудио", "../track.m4a")))
        assertFalse(audio.matchesLegacyPath(listOf("videos", "Аудио", "track.mp4")))
    }

    @Test fun m4aKeepsItsOwnExtensionAndCannotOverwriteItsVideo() {
        val video = folder.newFile("Запись.mp4").apply { writeText("original") }
        fun publish(text: String): File {
            val part = folder.newFile("audio.part").apply { writeText(text) }
            return publishLegacy(part, folder.root, "Запись", "m4a")
        }
        val first = publish("first")
        val second = publish("second")
        assertEquals("Запись.m4a", first.name)
        assertEquals("Запись (1).m4a", second.name)
        assertEquals("original", video.readText())
        assertEquals("first", first.readText())
        assertEquals("second", second.readText())
    }

    @Test fun savePlaybackAndShareUseTheSameAudioMimeAndRejectWrongDeleteTypes() {
        val audio = Transfer("url", "Запись", AUDIO_SELECTOR, 0, "m4a", 9L)
        val mp3 = audio.copy(ext = "mp3", selector = AUDIO_MP3_SELECTOR)
        val video = audio.copy(ext = "mp4", selector = "auto")
        assertEquals("audio/mp4", audio.mediaMime)
        assertEquals("audio/mpeg", mp3.mediaMime)
        assertEquals("video/mp4", video.mediaMime)
        assertTrue(isAudioMime(audio.mediaMime))
        assertTrue(isAudioMime(mp3.mediaMime))
        assertFalse(isAudioMime(video.mediaMime))
        for (type in listOf("audio/mp4", "audio/m4a", "audio/x-m4a")) {
            assertTrue(audio.matchesSavedType(type))
            assertFalse(mp3.matchesSavedType(type))
            assertFalse(video.matchesSavedType(type))
        }
        for (type in listOf("audio/mpeg", "audio/mp3")) {
            assertTrue(mp3.matchesSavedType(type))
            assertFalse(audio.matchesSavedType(type))
            assertFalse(video.matchesSavedType(type))
        }
        assertTrue(video.matchesSavedType(video.mediaMime))
        for (other in listOf(video.mediaMime, "audio/wav", "application/octet-stream", null)) {
            assertFalse(audio.matchesSavedType(other))
            assertFalse(mp3.matchesSavedType(other))
        }
    }

    @Test fun mp3CanBeSavedAlongsideM4aInTheSameAudioFolder() {
        val dir = legacyDirectory(folder.root, audio = true)
        val m4a = File(dir, "Запись.m4a").apply { writeText("old") }
        val pending = File(dir, "clip.part").apply { writeText("new") }
        val file = publishLegacy(pending, dir, "Запись", "mp3")
        val task = Transfer("url", "Запись", AUDIO_MP3_SELECTOR, 0, "mp3", file.length())
        assertEquals("Запись.mp3", file.name)
        assertEquals("new", file.readText())
        assertEquals("old", m4a.readText())
        assertTrue(task.matchesMediaFolder("Download", "Download/YouKach/Аудио/"))
        assertTrue(task.matchesLegacyPath(listOf("videos", "Аудио", file.name)))
        assertFalse(task.matchesLegacyPath(listOf("videos", "Аудио", m4a.name)))
    }

    @Test fun preserveExistingVideoOnSimultaneousCompletion() {
        val dir=folder.root
        val old=File(dir,"Пролёт.mp4").apply {writeText("old")}
        val pool=Executors.newFixedThreadPool(2)
        try{
            val results=(1..2).map { n-> pool.submit<File> {
                val pending=File.createTempFile("clip",".part",dir).apply {writeText("test$n")}
                publishLegacy(pending,dir,"Пролёт","mp4")
            } }.map {it.get()}
            assertEquals("old",old.readText())
            assertEquals(setOf("test1","test2"),results.map {it.readText()}.toSet())
            assertEquals(3,dir.listFiles()!!.size)
        } finally {pool.shutdownNow()}
    }
    @Test fun noEmptyFinalOnFailure() {
        val dir=folder.root
        assertTrue(runCatching { publishLegacy(File(dir,"missing"),dir,"clip","mp4") }.isFailure)
        assertTrue(dir.listFiles()!!.isEmpty())
    }
    @Test fun badDestinationRefused() {
        val dir=folder.root
        val pending=folder.newFile("x.part")
        assertTrue(runCatching { publishLegacy(pending,dir,"../escape","mp4") }.isFailure)
        assertTrue(runCatching { publishLegacy(pending,dir,"movie","zip") }.isFailure)
        assertTrue(pending.exists())
    }
    @Test fun filesWithNonLatinNames(){
        val name=cleanName("  Они / я .. ")
        assertEquals("Они я",name)
        assertEquals(name,cleanName(name))
    }

    @Test fun neverPublishesZeroByteVideo() {
        val temp = folder.newFile("empty.part")
        assertThrows(IllegalArgumentException::class.java) {
            publishLegacy(temp,folder.root,"empty","mp4")
        }
        assertFalse(File(folder.root,"empty.mp4").exists())
    }

    @Test fun recognizesStorageErrorReportedByInnerStream() {
        val disk = java.io.IOException("ENOSPC")
        val problem = java.io.IOException("Failed to close descriptor", disk)
        assertTrue(userError(problem).contains("места"))
    }
}
