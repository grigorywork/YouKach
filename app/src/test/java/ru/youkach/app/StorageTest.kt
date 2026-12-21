package ru.youkach.app

import java.io.File
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StorageTest {
    @get:Rule val folder=TemporaryFolder()
    @Test fun preserveExistingVideoOnSimultaneousCompletion() {
        val dir=folder.root
        val old=File(dir,"Пролёт.mp4").apply {writeText("old")}
        val pool=Executors.newFixedThreadPool(2)
        try{
            val results=(1..2).map { n-> pool.submit<File> {
                val pending=File.createTempFile("clip",".part",dir).apply {writeText("test$n")}
                publishLegacy(pending,dir,"Пролёт","mp4")
            } }.map {it.get()}
            assertEquals("old",old.readText())
            assertEquals(setOf("test1","test2"),results.map {it.readText()}.toSet())
            assertEquals(3,dir.listFiles()!!.size)
        } finally {pool.shutdownNow()}
    }
    @Test fun noEmptyFinalOnFailure() {
        val dir=folder.root
        assertTrue(runCatching { publishLegacy(File(dir,"missing"),dir,"clip","mp4") }.isFailure)
        assertTrue(dir.listFiles()!!.isEmpty())
    }
    @Test fun badDestinationRefused() {
        val dir=folder.root
        val pending=folder.newFile("x.part")
        assertTrue(runCatching { publishLegacy(pending,dir,"../escape","mp4") }.isFailure)
        assertTrue(runCatching { publishLegacy(pending,dir,"movie","zip") }.isFailure)
        assertTrue(pending.exists())
    }
    @Test fun filesWithNonLatinNames(){
        val name=cleanName("  Они / я .. ")
        assertEquals("Они я",name)
        assertEquals(name,cleanName(name))
    }

    @Test fun neverPublishesZeroByteVideo() {
        val temp = folder.newFile("empty.part")
        assertThrows(IllegalArgumentException::class.java) {
            publishLegacy(temp,folder.root,"empty","mp4")
        }
        assertFalse(File(folder.root,"empty.mp4").exists())
    }

    @Test fun recognizesStorageErrorReportedByInnerStream() {
        val disk = java.io.IOException("ENOSPC")
        val problem = java.io.IOException("Failed to close descriptor", disk)
        assertTrue(userError(problem).contains("места"))
    }
}
