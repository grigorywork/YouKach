package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class MotionTest {
    @Test fun settingsReturnToInvokingPage() {
        for (page in listOf(Route.HOME, Route.DOWNLOADS)) {
            assertTrue(page.openSettings().settings)
            assertEquals(page, page.openSettings().back())
            assertEquals(page.openSettings(), page.openSettings().openSettings())
        }
    }

    @Test fun backFromLibraryAndNotificationIsHome() {
        assertEquals(Route.HOME, Route.DOWNLOADS.back())
        assertEquals(Route.HOME, Route.HOME.back())
        assertEquals(Route.HOME, Route.DOWNLOADS.openSettings().back().back())
    }

    @Test fun repeatedNavigationIsReversibleAndDoesNotStack() {
        var current = Route.HOME
        repeat(1000) {
            for (step in listOf(Route.DOWNLOADS, Route.DOWNLOAD_SETTINGS, Route.DOWNLOADS, Route.HOME)) {
                assertEquals(-current.from(step), step.from(current))
                assertEquals(if (current.depth < step.depth) 1 else -1, step.from(current))
                current = step
            }
        }
        for (page in Route.entries) assertEquals(0, page.from(page))
    }

    @Test fun disappearingBadgeHoldsItsValueWithoutAFalseSingleDownload() {
        assertEquals(0, badgeCount(0, 0))
        assertEquals(9, badgeCount(0, 9))
        assertEquals(1, badgeCount(1, 9))
        assertEquals(99, badgeCount(99, 100))
        assertEquals(100, badgeCount(Int.MAX_VALUE, 0))
        assertEquals(100, badgeCount(0, 100))
    }

    @Test fun collapsedRecentGroupIsAnUnchangedPrefixOfExpandedHistory() {
        val history = List(25) { index ->
            Transfer(Links.WATCH + "abcdefghijk", "Ролик $index", "auto", 720, "mp4", 100,
                id = "item-$index", stage = if (index % 2 == 0) Stage.FINISHED else Stage.WAIT,
                uri = "content://media/external/video/media/$index")
        }
        for (n in 0..history.size) {
            val sample = history.take(n)
            assertEquals(recentVideos(sample, all = true).take(RECENT_LIMIT), recentVideos(sample))
        }
    }
}
