package ru.youkach.app

import org.junit.Assert.*
import org.junit.Test

class QueueTest {
    private fun t(i:Int,stage:Stage=Stage.WAIT)=Transfer("https://www.youtube.com/watch?v="+i.toString().padStart(11,'0'),"Film $i","auto",1080,"mp4",0,id="id$i",stage=stage)
    @Test fun activeAndRepeatedItemsAreNotDuplicated(){
        val added=queueAdditions(listOf(t(1,Stage.SAVING),t(3,Stage.FAILED)),listOf(t(1),t(2),t(2),t(3)))
        assertEquals(listOf(t(2),t(3)),added)
    }
    @Test fun activeFirstThenQueueInPlaybackOrder() {
        val tasks=listOf(t(6),t(5),t(4,Stage.SAVING),t(3,Stage.CANCELED),t(2,Stage.FETCHING),t(1,Stage.FINISHED))
        assertEquals(listOf("id4","id2","id5","id6","id3","id1"),displayOrder(tasks).map{it.id})
    }
    @Test fun largeChannel(){
        val list=(1..10000).map { t(it) }
        val added=queueAdditions(list.take(1000),list+list)
        assertEquals(9000,added.size)
        assertEquals(added,displayOrder(added.asReversed()))
    }
    @Test fun restart(){
        for(s in Stage.entries){
            val task=t(0,s)
            val restored=Transfer.restore(task.json())
            assertFalse(restored.active)
            assertEquals(if(task.active)Stage.FAILED else s,restored.stage)
        }
    }

    @Test fun collectionSkipsAnAlreadyRunningSingleDownload() {
        val single = t(8,Stage.FETCHING).copy(selector="137+140")
        val sameUrl = t(8).copy(id="extra")
        assertTrue(queueAdditions(listOf(single),listOf(sameUrl)).isEmpty())
        assertTrue(queueAdditions(listOf(sameUrl),listOf(single.copy(stage=Stage.WAIT))).isEmpty())
        assertEquals(1,queueAdditions(emptyList(),listOf(single.copy(stage=Stage.WAIT), sameUrl)).size)
    }
    @Test fun workerIdsCannotCollide() {
        val first=t(1)
        val collision=t(2).copy(id=first.id)
        assertTrue(queueAdditions(listOf(first),listOf(collision)).isEmpty())
        assertEquals(listOf(first),queueAdditions(emptyList(),listOf(first,collision)))
    }
    @Test fun requestingTwoExplicitQualitiesIsAllowed() {
        val first=t(1).copy(selector="22")
        val another=t(1).copy(selector="18",id="new")
        assertEquals(listOf(another),queueAdditions(listOf(first),listOf(another)))
    }

    @Test fun rapidRetryWaitsForPreviousAttemptCleanup() {
        val retry=t(1)
        val other=t(2)
        assertEquals(other,nextPending(listOf(other,retry),setOf(retry.id)))
        assertNull(nextPending(listOf(retry),setOf(retry.id)))
        assertEquals(retry,nextPending(listOf(retry),emptySet()))
    }
}
