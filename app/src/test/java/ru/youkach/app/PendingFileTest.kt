package ru.youkach.app

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PendingFileTest {
    @get:Rule val folder = TemporaryFolder()
    private fun sample() = folder.newFile().apply { writeBytes(ByteArray(140_001) { it.toByte() }) }

    @Test fun closeHappensBeforePublication() {
        val src = sample()
        var closed = false
        val out = object : ByteArrayOutputStream() {
            override fun close() { super.close(); closed = true }
        }
        val record = writePending(src, src.length(), { out }, { fail("unexpected cleanup") }) {
            assertTrue(closed)
            assertArrayEquals(src.readBytes(), out.toByteArray())
            "published"
        }
        assertEquals("published", record)
    }
    @Test fun interruptedCopyNeverPublishes() {
        val src = sample()
        for (error in listOf("open","write","close","truncated","commit")) {
            var cleanupCount = 0
            var commitCount = 0
            val out = object : ByteArrayOutputStream() {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (error == "write" && size() > 0) throw IOException("ENOSPC")
                    super.write(b,off,len)
                }
                override fun close() {
                    if (error == "close") throw IOException("close")
                    super.close()
                }
            }
            val problem = assertThrows(IOException::class.java) {
                val expected = src.length() + if (error == "truncated") 1 else 0
                writePending(src,expected,{
                    if (error == "open") throw IOException("open")
                    out
                },{ cleanupCount++ }) {
                    commitCount++
                    if (error == "commit") throw IOException("commit")
                }
            }
            assertEquals(1, cleanupCount)
            assertEquals(if (error == "commit") 1 else 0,commitCount)
            if (error == "write") assertTrue(userError(problem).contains("места"))
        }
    }
    @Test fun failedRollbackDoesNotMaskTheReason() {
        val src = sample()
        val failure = assertThrows(IOException::class.java) {
            writePending(src,src.length(),{ throw IOException("ENOSPC") }, { error("cleanup") }) { fail() }
        }
        assertEquals("ENOSPC",failure.message)
        assertEquals("cleanup",failure.suppressed.single().message)
    }
}
