package ru.youkach.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadRequestsTest {
    @get:Rule val folder = TemporaryFolder()
    private val video = "https://www.youtube.com/watch?v=BaW_jenozKc"
    private val playlist = "https://www.youtube.com/playlist?list=PLabcdefghij"
    private val task = Transfer(video, "Клип", "137+140", 1080, "mp4", 100)
    private var time = 0L
    private val cache = MetadataCache({ time }, ttlMillis = 90, maxChars = 4)

    @Test fun mailDownloadsUpgradeDirectHttpForManualAndAutomaticSelection() {
        val mail = "https://my.mail.ru/corp/test/video/_myvideo/9.html"
        val expected = listOf(
            "--replace-in-metadata", "video:url", "^http://", "https://",
            "--replace-in-metadata", "video:protocol", "^http$", "https"
        )
        for (manual in listOf(false, true)) {
            val item = task.copy(url = mail, selector = if (manual) "360p" else "auto")
            val metadata = if (manual) File(folder.root, "metadata.json") else null
            val args = DownloadRequests.download(item, folder.root, metadata).buildCommand()
            assertTrue(expected in args.windowed(expected.size))
            assertEquals(2, args.count { it == "--replace-in-metadata" })
            assertEquals(manual, "--load-info-json" in args)
        }
        val output = File("build/qa")
        output.mkdirs()
        File(output, "mail-https.txt").writeText(expected.joinToString("\n"))
    }

    @Test fun mailUpgradeIsNotAppliedToOtherSitesOrWhileInspecting() {
        val flag = "--replace-in-metadata"
        assertFalse(flag in DownloadRequests.download(task, folder.root, null).buildCommand())
        assertFalse(flag in DownloadRequests.inspect("https://my.mail.ru/video/embed/123").buildCommand())
    }

    @Test fun oneInspectionIsUsedOnce() {
        cache.put(video, "one")
        time = 89
        assertEquals("one", cache.take(video))
        assertNull(cache.take(video))
    }

    @Test fun staleOrOversizedInspectionIsNeverReused() {
        cache.put(video, "one")
        time = 90
        assertNull(cache.take(video))
        cache.put(video, "new")
        cache.put(video, "larger")
        assertNull(cache.take(video))
    }

    @Test fun evictionKeepsTwoMostRecentInspections() {
        cache.put("a", "1")
        cache.put("b", "2")
        cache.put("a", "3")
        cache.put("c", "4")
        assertNull(cache.take("b"))
        assertEquals("3", cache.take("a"))
        assertEquals("4", cache.take("c"))
    }

    @Test fun clipAndPlaylistNeverMix() {
        val single = DownloadRequests.inspect(video).buildCommand()
        val multiple = DownloadRequests.list(playlist).buildCommand()
        assertTrue(single.containsAll(listOf("--no-playlist", "--skip-download", video)))
        assertTrue(multiple.containsAll(listOf("--yes-playlist", "--skip-download", "--lazy-playlist", playlist)))
        assertThrows(IllegalArgumentException::class.java) { DownloadRequests.inspect(playlist) }
        assertThrows(IllegalArgumentException::class.java) { DownloadRequests.list(video) }
        assertThrows(IllegalArgumentException::class.java) {
            DownloadRequests.download(task.copy(url = playlist), folder.root, null)
        }
    }

    @Test fun acceptsOnlySupportedCanonicalVideoAddresses() {
        for (invalid in listOf("https://example.org", "see $video", "$video&list=PLabcdefghij")) {
            assertThrows(IllegalArgumentException::class.java) { DownloadRequests.inspect(invalid) }
        }
    }

    @Test fun disableExternalConfigurationAndPluginsForEveryOperation() {
        val requests = listOf(DownloadRequests.inspect(video), DownloadRequests.list(playlist),
            DownloadRequests.download(task, folder.root, null),
            DownloadRequests.download(task, folder.root, folder.newFile("metadata.json")))
        for (request in requests) {
            val command = request.buildCommand()
            assertTrue(command.containsAll(listOf("--ignore-config", "--no-plugin-dirs",
                "--no-cache-dir", "--no-remote-components")))
            assertFalse(command.any { it.contains("cookies") || it.contains("password") || it == "--enable-file-urls" })
        }
    }

    @Test fun cachedRequestDoesNotRetrieveVideoTwice() {
        val metadata = folder.newFile("data.json")
        val request = DownloadRequests.download(task, folder.root, metadata)
        assertFalse(video in request.buildCommand())
        assertEquals(metadata.absolutePath, request.getOption("--load-info-json"))
        assertEquals("137+140", request.getOption("-f"))
        assertEquals("mp4", request.getOption("--merge-output-format"))
        val retry = DownloadRequests.download(task, folder.root, null)
        assertTrue(video in retry.buildCommand())
        assertFalse(retry.hasOption("--load-info-json"))
    }

    @Test fun rejectsIncompleteOrAmbiguousOutputs() {
        folder.newFile("clip.mp4.part").writeText("incomplete")
        val clip = folder.newFile("clip.mp4")
        assertThrows(UserProblem::class.java) { DownloadRequests.output(folder.root) }
        clip.writeText("complete")
        assertEquals(clip, DownloadRequests.output(folder.root))
        folder.newFile("clip.mkv").writeText("other")
        assertThrows(UserProblem::class.java) { DownloadRequests.output(folder.root) }
    }
}
