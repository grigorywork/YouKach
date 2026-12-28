package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class DownloadViewTest {
    private val job = Transfer(Links.WATCH + "abcdefghijk", "Ролик", "auto", 0, "mp4", 9_000_000_000L,
        stage = Stage.PAUSED, partialBytes = 4_500_000_000L)

    @Test fun previousChoiceIsKeptUntilAViewIsSelected() {
        assertEquals(DownloadView.CARDS, DownloadView.restore(null, false))
        assertEquals(DownloadView.COMPACT, DownloadView.restore(null, true))
        assertEquals(DownloadView.COMPACT, DownloadView.restore("obsolete", true))
        for (view in DownloadView.entries) {
            assertEquals(view, DownloadView.restore(view.name, view != DownloadView.COMPACT))
        }
    }

    @Test fun partialBarHandlesUnknownTotalsAndLargeCounters() {
        assertEquals(.5f, pausedFraction(job), 0f)
        assertEquals(0f, pausedFraction(job.copy(bytes = 0)), 0f)
        assertEquals(0f, pausedFraction(job.copy(partialBytes = -1)), 0f)
        assertEquals(1f, pausedFraction(job.copy(partialBytes = Long.MAX_VALUE)), 0f)
    }

    @Test fun filteringAndOrderingALargeSnapshotPreservesOnlyMatchingActions() {
        val audio = job.copy(id = "paused", ext = "mp3", selector = AUDIO_MP3_SELECTOR)
        val active = audio.copy(id = "now", stage = Stage.FETCHING)
        val pending = List(25_000) {
            job.copy(id = "t$it", stage = Stage.WAIT, ext = if (it % 2 == 0) "m4a" else "mp4")
        }
        val finished = audio.copy(id = "done", stage = Stage.FINISHED)
        val input = pending + listOf(audio, job, active, finished)
        val ordered = DownloadFilter.AUDIO.ordered(input)
        assertEquals(listOf(active, audio), ordered.take(2))
        assertEquals(pending.asReversed().filter { it.isAudio }, ordered.drop(2).dropLast(1))
        assertEquals(listOf("done"), historyIds(ordered).toList())
        assertEquals(finished, ordered.last())
        assertEquals(12_501, DownloadFilter.VIDEO.ordered(input).size)
        assertEquals(input.size, DownloadFilter.ALL.ordered(input).size)
    }

    @Test fun pausedRowsStayReachableWhileTheQueueIsMoving() {
        val active = job.copy(id = "active", stage = Stage.FETCHING)
        val waiting = List(20_000) { job.copy(id = "waiting$it", stage = Stage.WAIT) }
        val jobs = waiting + listOf(active, job)
        val order = displayOrder(jobs)
        assertEquals(listOf(active, job), order.take(2))
        assertEquals(waiting.asReversed(), order.drop(2))
        assertEquals(waiting.last(), nextPending(jobs, setOf(active.id)))
        assertEquals(listOf(active, job), QueueOverview(jobs).visible)
        assertEquals(20_001, QueueOverview(jobs).count)
        assertFalse(historyIds(jobs).contains(job.id))
    }
}
