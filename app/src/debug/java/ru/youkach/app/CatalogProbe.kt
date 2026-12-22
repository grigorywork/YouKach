package ru.youkach.app

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Send a local multi-tab catalog through the actual Android engine and its output reader. */
class CatalogProbe : Instrumentation() {
    private val result = Bundle()
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val metadata = File(targetContext.cacheDir, "local-playlist.json")
        try {
            Engine.warm(targetContext)
            metadata.writeText(playlist("Канал", listOf(
                playlist("Видео", (1..100).map(::video)),
                playlist("Shorts", (81..200).map(::video)),
                playlist("Эфиры", (191..300).map(::video))
            )))
            runBlocking { withTimeout(300_000) { exercise(metadata) } }
            // VK's flat extractor supplies an owner/video id, often without a title.
            // Every fixture URL stays local, including when a test fails unexpectedly.
            val ids = listOf("-901_15", "702_67", "-901_15", "-12345_6789")
            metadata.writeText(playlist("Подборка VK", ids.map {
                """{"_type":"url","id":"$it","url":"http://127.0.0.1:1/video$it"}"""
            }))
            runBlocking { withTimeout(180_000) { vkPlaylist(metadata, ids.distinct()) } }
            result.putString("check", "PASS")
        } catch (e: Exception) {
            result.putString("check", "FAILED ${e.javaClass.simpleName}")
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "CatalogProbe.kt" }.toString())
        } finally {
            metadata.delete()
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    private suspend fun vkPlaylist(metadata: File, ids: List<String>) {
        val link = requireNotNull(Links.extract("https://vk.com/video/playlist/-901_45"))
        val feed = Catalog(link)
        try {
            feed.loadFrom(Dispatchers.Main.immediate) { emit ->
                val request = DownloadRequests.list(feed.url, metadata).addOption("--no-clean-info-json")
                YoutubeDL.execute(request, UUID.randomUUID().toString(), false) { _, _, line -> emit(line) }
            }
            val listing = feed.state.first { !it.loading }
            check(listing.problem == null && listing.name == "Подборка VK")
            val jobs = listing.videos.map { it.task(720) }
            check(jobs.map { it.url } == ids.map { "https://vkvideo.ru/video$it" })
            check(jobs.all { "--no-playlist" in DownloadRequests.download(it, metadata.parentFile!!, null).buildCommand() })
            result.putInt("vkUnique",jobs.size)
            result.putString("vkPlaylist","PASS")
        } finally {
            feed.stop()
        }
    }

    private fun video(i: Int) =
        """{"_type":"url","id":"qa${100000000 + i}","url":"http://127.0.0.1:1/$i","title":"Ролик $i","duration":$i,"availability":"public"}"""

    // The engine detects a recursive playlist when parent and child share a webpage URL.
    private fun playlist(title: String, entries: List<String>) =
        """{"_type":"playlist","title":"$title","id":"$title","webpage_url":"http://127.0.0.1:1/list/${android.net.Uri.encode(title)}","extractor":"generic","extractor_key":"Generic","entries":[${entries.joinToString(",")}]}"""

    private suspend fun exercise(metadata: File) = withContext(Dispatchers.Main.immediate) {
        val feed = Catalog("https://www.youtube.com/@sample")
        val n = AtomicInteger()
        val end = CompletableDeferred<String?>()
        val started = SystemClock.elapsedRealtime()
        try {
            feed.loadFrom(Dispatchers.Main.immediate) { emit ->
                val request = DownloadRequests.list(feed.url, metadata).addOption("--no-clean-info-json")
                YoutubeDL.execute(request, UUID.randomUUID().toString(), false) { _, _, line ->
                    if (line.startsWith("{")) n.incrementAndGet()
                    emit(line)
                }
            }
            val first = feed.state.first { it.videos.isNotEmpty() || !it.loading }
            result.putLong("preview_ms", SystemClock.elapsedRealtime() - started)
            result.putInt("preview_count", first.videos.size)
            result.putString("problem", first.problem ?: "none")
            val all = first.videos.toMutableList()
            if (first.loading) {
                feed.follow({ all.addAll(it) }, { end.complete(it) })
                feed.detach()
                check(end.await() == null)
            }
            result.putLong("end_ms", SystemClock.elapsedRealtime() - started)
            result.putInt("rows", n.get())
            result.putInt("unique", all.size)
            check(first.loading && first.name == "Видео")
            check(n.get() == 330 && all.size == 300)
            check(all == feed.state.value.videos)
            all.forEachIndexed { index, item ->
                check(item.title == "Ролик ${index + 1}" && item.duration == index + 1)
            }
        } finally {
            feed.stop()
        }
    }
}
