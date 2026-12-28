package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class HistorySelectionTest {
    private fun entry(id: String, stage: Stage) =
        Transfer("same", "Видео", "18", 360, "mp4", 123L, id = id, stage = stage, uri = "content://media/$id")

    @Test fun filteredHistoryCannotSelectOrRemoveHiddenOrActiveFiles() {
        val video = entry("v", Stage.FINISHED)
        val audio = entry("a", Stage.FINISHED).copy(ext = "m4a", selector = AUDIO_SELECTOR)
        val paused = audio.copy(id = "paused", stage = Stage.PAUSED, ext = "mp3", selector = AUDIO_MP3_SELECTOR)
        val waiting = video.copy(id = "waiting", stage = Stage.WAIT)
        val tasks = listOf(paused, video, audio, waiting)
        assertSame(tasks, DownloadFilter.ALL.visible(tasks))
        assertEquals(listOf(video, waiting), DownloadFilter.VIDEO.visible(tasks))
        assertEquals(listOf(paused, audio), DownloadFilter.AUDIO.visible(tasks))
        val selection = historyIds(DownloadFilter.AUDIO.visible(tasks))
        assertEquals(setOf("a"), selection)
        val (kept, removed) = removeFromHistory(tasks, selection)
        assertEquals(listOf(paused, video, waiting), kept)
        assertEquals(listOf(audio), removed)
    }

    @Test fun selectedRecordsDoNotAffectOtherRowsWithSameTitleAndUrl() {
        val tasks = List(6) { entry("$it",Stage.FINISHED) }
        val (kept, removed) = removeFromHistory(tasks, setOf("4","1","unknown"))
        assertEquals(listOf("0","2","3","5"),kept.map { it.id })
        assertEquals(listOf(tasks[1],tasks[4]),removed)
    }

    @Test fun activeJobsAreNotSelectableEvenWithStaleIds() {
        val tasks = Stage.entries.map { entry(it.name,it) }
        val ids = historyIds(tasks)
        assertEquals(setOf("FINISHED","FAILED","CANCELED"),ids)
        val (kept, removed) = removeFromHistory(tasks,tasks.map { it.id }.toSet())
        assertEquals(setOf("FETCHING","SAVING","WAIT","PAUSED"), kept.map { it.id }.toSet())
        assertEquals(ids, removed.map { it.id }.toSet())
    }

    @Test fun confirmationCannotRemoveLaterCompletionsOrRetries() {
        val a = entry("a",Stage.FAILED)
        val b = entry("b",Stage.FETCHING)
        val selection = historyIds(listOf(a,b))
        val current = listOf(a.copy(stage = Stage.WAIT), b.copy(stage = Stage.FINISHED))
        assertEquals(current to emptyList<Transfer>(), removeFromHistory(current,selection))
        assertEquals(current to emptyList<Transfer>(), removeFromHistory(current,emptySet()))
    }

    @Test fun failedOrRefusedDeviceDeletionKeepsTheEntry() {
        val tasks = List(4) { entry("$it",Stage.FINISHED) }
        val result = removeSelectedFiles(tasks) {
            when (it.id) {
                "0" -> true
                "1" -> throw SecurityException()
                "2" -> throw java.io.IOException()
                else -> false
            }
        }
        assertEquals(3,result.failed)
        assertEquals(setOf("0"),result.ids)
    }

    @Test fun neverIssueFileOperationsForActiveOrFailedTasks() {
        val list = Stage.entries.map { entry(it.name,it) }
        val attempted = mutableListOf<String>()
        val result = removeSelectedFiles(list) { attempted.add(it.id) }
        assertEquals(listOf("FINISHED"),attempted)
        assertEquals(historyIds(list),result.ids)
        assertEquals(0,result.failed)
    }

    @Test fun duplicateUrisAreDeletedOnlyOnce() {
        val first = entry("a",Stage.FINISHED)
        val second = first.copy(id = "b")
        var count = 0
        val result = removeSelectedFiles(listOf(first,second)) { count++; true }
        assertEquals(1,count)
        assertEquals(setOf("a","b"),result.ids)
    }
}
