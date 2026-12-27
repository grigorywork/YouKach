package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class QuickShareTest {
    private val canonical = Links.WATCH + "abcdefghijk"
    private val link = Links.firstSupported("Текст https://youtu.be/abcdefghijk?list=PLabcdefghij&si=sample")

    @Test fun requiresConsentAndDropsCaption() {
        assertEquals(QuickShare.Confirm(canonical), QuickShare.receive(link, false))
    }

    @Test fun ignoresHostileAndUnsupportedInput() {
        for (text in listOf("content://fake/path", "https://youtube.com@evil.example/watch?v=abcdefghijk", "not a link")) {
            assertTrue(QuickShare.receive(Links.firstSupported(text), true) is QuickShare.Problem)
        }
    }

    @Test fun neverDownloadsACollectionAutomatically() {
        for (url in listOf("https://youtube.com/playlist?list=PLabcdefghij", "https://youtube.com/@mychannel",
            "https://vkvideo.ru/playlist/-900_45")) {
            val parsed = requireNotNull(Links.firstSupported(url))
            assertTrue(QuickShare.receive(parsed, true) is QuickShare.Problem)
        }
    }

    @Test fun videoWithinPlaylistUsesOnlyItsOwnAddress() {
        val state = QuickShare.receive(link, true) as QuickShare.Prepare
        val job = state.task(720, "chosen")
        assertTrue(state.automatic)
        assertEquals(canonical, job.url)
        assertEquals("auto", job.selector)
        assertEquals(720, job.quality)
        assertEquals("chosen", job.folder)
        assertEquals(Stage.WAIT, job.stage)
        assertTrue(queueAdditions(listOf(job), listOf(state.task(720, "chosen"))).isEmpty())
    }

    @Test fun offersOnlyTheRequestedCompletedFileOnce() {
        val state = QuickShare.Pending("mine")
        val job = (QuickShare.receive(link, true) as QuickShare.Prepare).task(0, "")
            .copy(id = "mine", stage = Stage.FINISHED, uri = "content://media/external/downloads/1")
        assertTrue(state.canOffer(job))
        assertFalse(state.copy(offered = true).canOffer(job))
        assertFalse(state.canOffer(null))
        assertFalse(state.canOffer(job.copy(uri = "")))
        assertFalse(state.canOffer(job.copy(id = "other")))
        Stage.entries.filter { it != Stage.FINISHED }.forEach { assertFalse(state.canOffer(job.copy(stage = it))) }
    }

    @Test fun decliningNotificationsStillStartsOnlyTheConfirmedVideo() {
        val prompt = QuickShare.Permission(canonical, notifications = true)
        assertEquals(QuickShare.Prepare(canonical, false), prompt.result(prompt, false))
        assertEquals(QuickShare.Prepare(canonical, false), prompt.result(prompt, true))
    }

    @Test fun oldPermissionReplyCannotStartAnotherRequestEvenForSameAddress() {
        val prompt = QuickShare.Permission(canonical, notifications = true)
        val replacement = QuickShare.Permission(canonical, notifications = true)
        assertSame(replacement, prompt.result(replacement, true))
        val other = QuickShare.Confirm(Links.WATCH + "abcdefghijl")
        assertSame(other, prompt.result(other, false))
        val running = QuickShare.Pending("existing")
        assertSame(running, prompt.result(running, true))
    }

    @Test fun storageAccessIsStillRequiredOnLegacyDevices() {
        val prompt = QuickShare.Permission(canonical, notifications = false)
        assertTrue(prompt.result(prompt, false) is QuickShare.Problem)
        assertEquals(QuickShare.Prepare(canonical, false), prompt.result(prompt, true))
    }
}
