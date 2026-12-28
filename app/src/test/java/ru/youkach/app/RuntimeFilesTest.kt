package ru.youkach.app

import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val bundled get() = listOf(File("src/main/res/raw/ytdlp"), File("app/src/main/res/raw/ytdlp"))
        .first { it.isFile }
    private val runtime get() = folder.root.resolve(YoutubeDL.baseName).resolve(YoutubeDL.ytdlpDirName)
    private val binary get() = runtime.resolve(YoutubeDL.ytdlpBin)

    private fun install() = YtDlpRuntime.install(folder.root) { bundled.inputStream() }

    @Test fun validBinaryIsReusedAndSameSizeCorruptionIsRepaired() {
        install()
        YtDlpRuntime.install(folder.root) { error("A verified working copy must be reused") }
        RandomAccessFile(binary, "rw").use {
            val first = it.read()
            it.seek(0)
            it.write(first xor 1)
        }
        assertEquals(bundled.length(), binary.length())
        install()
        assertArrayEquals(bundled.readBytes(), binary.readBytes())
        assertEquals(listOf(binary), runtime.listFiles()!!.toList())
    }

    @Test fun failedVerificationOrReadNeverPublishesPartialBytes() {
        assertTrue(runtime.mkdirs())
        binary.writeText("previous")
        val damaged = bundled.readBytes().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        assertThrows(UserProblem::class.java) {
            YtDlpRuntime.install(folder.root) { damaged.inputStream() }
        }
        assertThrows(UserProblem::class.java) {
            YtDlpRuntime.install(folder.root) { byteArrayOf(1).inputStream() }
        }
        assertThrows(IOException::class.java) {
            YtDlpRuntime.install(folder.root) { throw IOException("unreadable resource") }
        }
        assertEquals("previous", binary.readText())
        assertEquals(listOf(binary), runtime.listFiles()!!.toList())
    }

    @Test fun runtimeDoesNotFollowLinksToFilesOrDirectories() {
        assertTrue(runtime.mkdirs())
        val target = folder.newFile("outside").apply { writeText("keep") }
        Files.createSymbolicLink(binary.toPath(), target.toPath())
        install()
        assertFalse(Files.isSymbolicLink(binary.toPath()))
        assertEquals("keep", target.readText())
        assertTrue(binary.delete())
        assertTrue(runtime.delete())
        val other = folder.newFolder("other")
        Files.createSymbolicLink(runtime.toPath(), other.toPath())
        assertThrows(IllegalStateException::class.java) { install() }
        assertTrue(other.listFiles()!!.isEmpty())
    }

    @Test fun startupRemovesOnlyMetadataInTaskDirectoriesAndPreservesResumeFiles() {
        val root = folder.newFolder("transfers")
        val unrelated = root.resolve("other").apply { mkdir() }.resolve("metadata.json").apply { writeText("keep") }
        val files = listOf("clip.mp4.part", "clip.resume", "audio.ready", "clip.m4a", "clip.info.json")
        val tasks = List(3) {
            root.resolve(UUID.randomUUID().toString()).apply {
                mkdir()
                resolve("metadata.json").writeText("temporary")
                files.forEach { resolve(it).writeText("keep") }
            }
        }
        assertTrue(removeStaleMetadata(root))
        assertTrue(removeStaleMetadata(root))
        for (dir in tasks) {
            assertFalse(dir.resolve("metadata.json").exists())
            files.forEach { assertEquals("keep", dir.resolve(it).readText()) }
        }
        assertEquals("keep", unrelated.readText())
    }

    @Test fun cleanupNeverDescendsIntoFoldersOrFollowsLinks() {
        val root = folder.newFolder("transfers")
        val external = folder.newFolder("outside")
        val keep = external.resolve("keep").apply { writeText("original") }
        val dir = root.resolve(UUID.randomUUID().toString()).apply { mkdir() }
        dir.resolve("clip.mp4.part").writeText("partial")
        Files.createSymbolicLink(dir.resolve("link").toPath(), external.toPath())
        assertTrue(discardTransfer(dir))
        assertFalse(dir.exists())
        Files.createSymbolicLink(dir.toPath(), external.toPath())
        assertFalse(discardTransfer(dir))
        assertFalse(discardTransfer(external))
        assertEquals("original", keep.readText())
    }

    @Test fun startupNeverTraversesLinkedDirectoriesOrMetadata() {
        val root = folder.newFolder("transfers")
        val outside = folder.newFolder("outside")
        val file = outside.resolve("metadata.json").apply { writeText("keep") }
        val task = root.resolve(UUID.randomUUID().toString()).apply { mkdir() }
        val link = Files.createSymbolicLink(task.resolve("metadata.json").toPath(), file.toPath())
        Files.createSymbolicLink(root.resolve(UUID.randomUUID().toString()).toPath(), outside.toPath())
        assertTrue(removeStaleMetadata(root))
        assertTrue(Files.isSymbolicLink(link))
        assertEquals("keep", file.readText())
        val externalTask = outside.resolve(UUID.randomUUID().toString()).apply { mkdir() }
        val metadata = externalTask.resolve("metadata.json").apply { writeText("keep") }
        val linkedRoot = Files.createSymbolicLink(folder.root.resolve("alias").toPath(), outside.toPath())
        assertTrue(removeStaleMetadata(linkedRoot.toFile()))
        assertEquals("keep", metadata.readText())
    }
}
