package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class CatalogQueueTest {
    private fun entry(id: Int, url: Int) = Transfer("url$url","Title","auto",0,"mp4",0,id = "id$id")

    @Test fun rejectedItemsDoNotConsumeAnotherItemsKey() {
        val added = queueAdditions(listOf(entry(1,1)),
            listOf(entry(1,2),entry(2,1),entry(2,2),entry(3,2),entry(3,3)))
        assertEquals(listOf(entry(2,2),entry(3,3)),added)
    }

    @Test fun automaticJobsMatchSequentialAcceptance() {
        val rng = Random(914)
        fun candidate() = entry(rng.nextInt(130),rng.nextInt(150))
        repeat(150) {
            val previous = List(rng.nextInt(250)) {
                candidate().copy(stage = Stage.entries.random(rng), selector = if (rng.nextBoolean()) "22" else "auto")
            }
            val incoming = List(rng.nextInt(130)) { candidate() }
            val active = previous.filter { it.active || it.stage == Stage.PAUSED }.toMutableList()
            val expected = incoming.filter { next ->
                active.none { it.id == next.id || it.url == next.url } && active.add(next)
            }
            assertEquals(expected,queueAdditions(previous,incoming))
        }
    }

    @Test fun completedOnlyHistoryKeepsItsOrder() {
        val history = List(500) { entry(it,it).copy(stage = Stage.FINISHED) }
        assertSame(history,displayOrder(history))
    }

    @Test fun smallPageInLargeHistoryResolvesCollisionsByFullValue() {
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val old = List(5000) { entry(it,it) } + entry(6000,6000).copy(id = "Aa", url = "Aa")
        val colliding = entry(6001,6001).copy(id = "BB", url = "BB")
        val additions = listOf(colliding, colliding.copy(id = "Aa"),entry(6002,22),
            entry(10,6003),entry(6002,6003))
        assertEquals(listOf(colliding,entry(6002,6003)),queueAdditions(old, additions))
    }
}
