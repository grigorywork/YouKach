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
}
