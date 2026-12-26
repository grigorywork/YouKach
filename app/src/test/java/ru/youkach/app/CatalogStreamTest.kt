package ru.youkach.app

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class CatalogStreamTest {
    private fun row(i: Int) = """{"id":"qa${100000000 + i}","title":"$i","playlist_title":"Канал"}"""

    private fun runWithUi(test: suspend (CoroutineDispatcher) -> Unit) {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { ui ->
            runBlocking { withTimeout(20_000) { withContext(ui) { test(ui) } } }
        }
    }

    @Test fun smallPlaylistAppearsBeforeTheNextPageArrives() = runWithUi { ui ->
        val list = Catalog("https://www.youtube.com/playlist?list=PLabcdefghij")
        val resume = CompletableDeferred<Unit>()
        list.loadFrom(ui) { emit ->
            repeat(10) { emit(row(it)) }
            resume.await()
            emit(row(10))
        }
        val preview = list.state.first { it.videos.size == 10 }
        assertTrue(preview.loading)
        assertEquals("Канал", preview.name)
        resume.complete(Unit)
        val final = list.state.first { !it.loading }
        assertEquals(11, final.videos.size)
        assertNull(final.problem)
    }

    @Test fun subscriberReceivesEveryUniqueVideoOnceAndInOrder() = runWithUi { ui ->
        val list = Catalog("https://www.youtube.com/@sample")
        val resume = CompletableDeferred<Unit>()
        val end = CompletableDeferred<String?>()
        list.loadFrom(ui) { emit ->
            repeat(25) { emit(row(it)) }
            resume.await()
            repeat(10_000) { i -> emit(row(i)) }
        }
        val preview = list.state.first { it.videos.size == 10 }
        val received = preview.videos.toMutableList()
        val sizes = mutableListOf<Int>()
        list.follow({ batch -> sizes.add(batch.size); received.addAll(batch) }, { end.complete(it) })
        list.detach()
        resume.complete(Unit)
        assertNull(end.await())
        assertEquals((0 until 10_000).toList(), received.map { it.title.toInt() })
        assertEquals(received, list.state.value.videos)
        assertTrue(sizes.all { it in 1..512 })
    }

    @Test fun cancellationReleasesAFullOutputBuffer() = runWithUi { ui ->
        val list = Catalog("https://www.youtube.com/@sample")
        val reachedCapacity = CountDownLatch(1)
        val finished = CompletableDeferred<Unit>()
        list.loadFrom(ui) { emit ->
            try {
                repeat(1000) { i ->
                    if (i == 256) reachedCapacity.countDown()
                    emit(row(i))
                }
            } finally {
                finished.complete(Unit)
            }
        }
        // Hold the UI thread deliberately so no row can be consumed before cancellation.
        assertTrue(reachedCapacity.await(5, TimeUnit.SECONDS))
        assertFalse(finished.isCompleted)
        list.detach()
        finished.await()
        assertTrue(list.state.value.videos.isEmpty())
    }

    @Test fun interruptedFeedKeepsAccessibleItemsAndReportsTheFailure() = runWithUi { ui ->
        val list = Catalog("https://www.youtube.com/playlist?list=PLabcdefghij")
        list.loadFrom(ui) { emit ->
            repeat(37) { emit(row(it)) }
            throw IOException("network disconnected")
        }
        val final = list.state.first { !it.loading }
        assertEquals(37, final.videos.size)
        assertEquals(userError(IOException("network disconnected")), final.problem)
    }
}
