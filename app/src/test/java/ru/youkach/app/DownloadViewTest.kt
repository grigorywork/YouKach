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
