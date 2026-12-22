package ru.youkach.app

import android.app.Instrumentation
import android.os.Bundle
import android.provider.DocumentsContract
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.CyclicBarrier

/** Write pairs of temporary files to the emulator's selected test directory, verify both, then remove them. */
class FolderProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        val app = targetContext.applicationContext as YouKach
        val files = File(app.cacheDir, "folder-" + UUID.randomUUID()).apply { mkdirs() }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val folder = app.folders.current
            check(folder.name == "YouKachQA" && folder.tree.isNotEmpty())
            checkFolder(app, folder.tree)
            result.putString("persisted", "PASS")
            val clip = app.assets.open("check.mp4").use { it.readBytes() }
            val payloads = listOf(clip, clip + byteArrayOf(0, 0, 0, 8, 102, 114, 101, 101))
            repeat(5) { attempt ->
                val title = "QA-" + UUID.randomUUID()
                val barrier = CyclicBarrier(2)
                val writes = payloads.mapIndexed { i, data ->
                    val source = File(files, "$i.mp4").apply { writeBytes(data) }
                    val task = Transfer(Links.WATCH + "abcdefghijk", title, "18", 360, "mp4", data.size.toLong(), folder = folder.tree)
                    pool.submit<android.net.Uri> {
                        barrier.await(20, TimeUnit.SECONDS)
                        saveVideo(app, source, task).first
                    }
                }
                val results = writes.map { runCatching { it.get(90, TimeUnit.SECONDS) } }
                try {
                    val uris = results.map { it.getOrThrow() }
                    check(uris.distinct().size == 2)
                    uris.forEachIndexed { index, uri ->
                        check(app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.contentEquals(payloads[index]))
                    }
                    result.putInt("uniqueFiles", (attempt + 1) * 2)
                } finally {
                    for (uri in results.mapNotNull { it.getOrNull() }.distinct()) {
                        check(DocumentsContract.deleteDocument(app.contentResolver, uri))
                    }
                }
            }
            result.putString("check", "PASS")
        } catch (e: Exception) {
            result.putString("check", "FAILED " + e.javaClass.simpleName)
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "FolderProbe.kt" }.toString())
        } finally {
            pool.shutdownNow()
            files.deleteRecursively()
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }
}
