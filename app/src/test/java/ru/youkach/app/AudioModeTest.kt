package ru.youkach.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AudioModeTest {
    @get:Rule val folder = TemporaryFolder()
    private val url = Links.WATCH + "abcdefghijk"
    private val entry = Entry(url, "Test", 60)
    private val aac = entry.task(AUDIO_LIMIT)
    private val mp3 = entry.task(AUDIO_MP3_LIMIT)

    @Test fun bestSeparateOrCombinedWithVideoFallback() {
        val clip = parseVideo(url, """{"formats":[{"format_id":"v","ext":"mp4","height":720,"acodec":"none"},
            {"format_id":"aa","ext":"m4a","acodec":"aac","vcodec":"none","filesize":123}]}""")
        assertEquals("v+aa",clip.preferred(0).selector)
        assertEquals(audioOption(123),clip.preferred(AUDIO_LIMIT))
        assertEquals(audioOption(mp3 = true),clip.preferred(AUDIO_MP3_LIMIT))
        val combined = parseVideo(url, """{"formats":[{"format_id":"x","ext":"mp4","acodec":"mp4a"}]}""")
        assertEquals(audioOption(),combined.audio)
        val silent = parseVideo(url, """{"formats":[{"format_id":"x","ext":"mp4","acodec":"none"}]}""")
        assertNull(silent.audio)
    }

    @Test fun audioOnlyAndProtectedMetadataAreDistinct() {
        val track = """{"format_id":"a","ext":"mp3","acodec":"mp3","vcodec":"none"}"""
        val sound = parseVideo(url, """{"formats":[$track]}""")
        assertTrue(sound.options.isEmpty())
        assertTrue(sound.preferred(0).isAudio)
        for (text in listOf("""{"has_drm":true,"formats":[$track]}""",
            """{"formats":[$track],"has_drm":true}""", """{"formats":[{"format_id":"a","ext":"mp3","has_drm":true}]}""")) {
            assertThrows(UserProblem::class.java) { parseVideo(url, text) }
        }
    }

    @Test fun linksStayOnTheOfficialService() {
        for (path in listOf("album/123/track/24","track/123","users/alice/playlists/8","album/12","playlists/lk.111-1")) {
            val link = "https://music.yandex.ru/$path"
            assertEquals(link,yandexMusicLink("слушать $link?utm=abc#t"))
            assertNull(Links.extract(link))
            val handoff = Links.firstPasted(sequenceOf(link))
            assertEquals(link,handoff?.canonical)
            assertTrue(QuickShare.receive(handoff, true) is QuickShare.Problem)
            assertThrows(IllegalArgumentException::class.java) {
                DownloadRequests.download(mp3.copy(url = link),folder.root,null)
            }
        }
        for (link in listOf("music.yandex.ru.example/track/123","https://evil.com/music.yandex.ru/track/42",
            "https://music.yandex.ru@evil.org/track/123", "https://music.yandex.ru:444/track/42",
            "https://music.yandex.ru/users/../playlists/123","https://music.yandex.ru/track/2%2F3"))
            assertNull(link,yandexMusicLink(link))
    }

    @Test fun formatsHaveIndependentQueueSlotsAndResumeIdentity() {
        val auto = entry.task(0)
        val exact = auto.copy(id="v",selector="18")
        val all = listOf(auto, aac, mp3)
        assertEquals(all,queueAdditions(emptyList(),all+all+exact))
        assertEquals(listOf(aac,mp3),queueAdditions(listOf(exact),all))
        assertEquals(listOf(auto),queueAdditions(listOf(aac,mp3),listOf(auto)))
        assertEquals(listOf(mp3),queueAdditions(listOf(aac), listOf(mp3,mp3.copy(id="2"))))
        for (task in listOf(aac,mp3)) {
            val paused = task.copy(stage = Stage.PAUSED, partialBytes = 123)
            assertEquals(paused,Transfer.restore(paused.json()))
            assertEquals("abc",Resume.selector(task,"YK1|\"abc\"|id"))
            assertTrue(queueAdditions(listOf(paused),listOf(task.copy(id="1"))).isEmpty())
            assertEquals(task.ext,QuickShare.Prepare(url,false).task(task.mediaKind,"").ext)
        }
    }

    @Test fun noNetworkWhenOriginalHasBeenCompleted() {
        val source = folder.newFile("clip.m4a").apply { writeBytes(ByteArray(2345)) }
        assertNull(AudioSource.cached(folder.root))
        assertEquals(source, AudioSource.complete(folder.root))
        assertEquals(source, AudioSource.cached(folder.root))
        source.appendText("truncated")
        assertThrows(UserProblem::class.java) { AudioSource.cached(folder.root) }
    }

    @Test fun rejectMoreThanOneCompletedSourceAndDoNotFollowLinks() {
        folder.newFile("clip.mp3").writeText("one")
        folder.newFile("clip.mp4").writeText("two")
        assertThrows(UserProblem::class.java) { AudioSource.complete(folder.root) }
        val tmp = folder.newFolder()
        java.nio.file.Files.createSymbolicLink(File(tmp,"clip.mp3").toPath(),File(folder.root,"clip.mp3").toPath())
        assertThrows(UserProblem::class.java) { AudioSource.complete(tmp) }
    }

    @Test fun conversionShowsNeitherAnOldSpeedNorAFalseCompletion() {
        val p = DownloadProgress(200,200,finished = true,bytesPerSecond = 123, conversion = "MP3")
        assertEquals(-1,p.percent)
        assertEquals("Аудио MP3",p.label)
        assertNull(p.speedLabel)
    }

    @Test fun modeSelectionAcrossAllSupportedHostsDoesNotAcceptArbitraryCommands() {
        val sites = requireNotNull(javaClass.getResourceAsStream("/video-sites.tsv"))
            .bufferedReader().useLines { rows -> rows.map { it.split('\t')[2] }.toList() }
        for (url in sites + listOf(this.url, "https://www.instagram.com/reel/ABCDE12/")) {
            for (task in listOf(mp3,aac)) {
                val args = DownloadRequests.download(task.copy(url=url), folder.root, null).buildCommand()
                assertEquals(if (task.isMp3) AUDIO_MP3_FILTER else AUDIO_FILTER, args[args.indexOf("-f")+1])
                assertTrue("--continue" in args)
                assertFalse("--merge-output-format" in args)
            }
        }
        for (bad in listOf(aac.copy(ext="mp3"),mp3.copy(selector="auto"),aac.copy(selector="best+other"))) {
            assertThrows(IllegalArgumentException::class.java) { DownloadRequests.download(bad, folder.root, null) }
        }
    }
}
