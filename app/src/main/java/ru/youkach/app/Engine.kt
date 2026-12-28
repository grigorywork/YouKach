package ru.youkach.app

import android.content.Context
import android.os.SystemClock
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.UUID

object Engine {
    const val VERSION = "2026.12.12"
    private val cache = MetadataCache(SystemClock::elapsedRealtime)
    @Volatile internal var ready = false
        private set

    @Synchronized fun warm(context: Context) {
        if (ready) return
        val app = context.applicationContext
        YtDlpRuntime.install(app.noBackupFilesDir) { app.resources.openRawResource(R.raw.ytdlp) }
        YoutubeDL.init(app)
        FFmpeg.init(app)
        ready = true
    }

    suspend fun list(context: Context, url: String, onRow: (String) -> Unit) {
        PublicCollections.list(url, onRow) { emit ->
            runInterruptible(Dispatchers.IO) {
                warm(context)
                val request = DownloadRequests.list(url)
                YoutubeDL.execute(request, UUID.randomUUID().toString(), false) { _, _, line -> emit(line) }
                Unit
            }
        }
    }

    suspend fun inspect(context: Context, url: String) = withContext(Dispatchers.IO) {
        warm(context)
        withTimeoutOrNull(90_000L) {
            val result = runInterruptible {
                YoutubeDL.execute(DownloadRequests.inspect(url), UUID.randomUUID().toString(), false, null)
            }
            parseVideo(url, result.out).also { cache.put(url, result.out) }
        } ?: throw UserProblem("Площадка долго не отвечает. Повторите попытку.")
    }

    internal suspend fun download(context: Context, t: Transfer, dir: File, report: (DownloadProgress) -> Unit): File =
        withContext(Dispatchers.IO) {
            warm(context)
            checkFolder(context, t.folder)
            val partial = Resume.bytes(dir)
            checkCapacity(context, dir, t.bytes, partial)
            if (t.isAudio) AudioSource.cached(dir)?.let { source ->
                return@withContext AudioConversion.finish(context, t, source, report)
            }
            val json = if (t.selector == "auto" || partial > 0) null else cache.take(t.url)
            val metadata = json?.let { File(dir, METADATA_FILE) }
            try {
                if (metadata != null) {
                    Files.newBufferedWriter(metadata.toPath(), Charsets.UTF_8, CREATE_NEW).use {
                        it.write(requireNotNull(json))
                    }
                }
                fetch(t, dir, metadata, report)
            } catch (e: YoutubeDLException) {
                // A previously inspected media URL may expire while the transfer is queued.
                if (metadata == null || httpStatus(e.message.orEmpty()) != 403) throw e
                fetch(t, dir, null, report)
            } finally {
                metadata?.delete()
            }
            if (t.isAudio) AudioConversion.finish(context, t, AudioSource.complete(dir), report)
            else DownloadRequests.output(dir)
        }

    internal suspend fun fetch(t: Transfer, dir: File, metadata: File?, report: (DownloadProgress) -> Unit) {
        val signature = Resume.expected(dir)
        if (signature != null) {
            val probe = DownloadRequests.download(t, dir, metadata, signature, verify = true)
            val fresh = runInterruptible {
                YoutubeDL.execute(probe, t.id, false, null).out.lineSequence().singleOrNull { it.startsWith("YK1|") }
            }
            Resume.verify(signature, fresh)
        }
        val request = DownloadRequests.download(t, dir, metadata, signature)
        val reader = ProgressReader(t)
        runInterruptible {
            YoutubeDL.execute(request, t.id, false) { _, _, line -> reader.accept(line)?.let(report) }
        }
    }
}
