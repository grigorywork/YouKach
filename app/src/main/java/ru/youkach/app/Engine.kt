package ru.youkach.app

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

object Engine {
    const val VERSION = "2026.12.12"
    private const val EXPECTED_BYTES = 3_080_686L
    private val cache = MetadataCache(SystemClock::elapsedRealtime)
    private var ready = false

    @Synchronized fun warm(context: Context) {
        if (ready) return
        val app = context.applicationContext
        installRuntime(app)
        YoutubeDL.init(app)
        FFmpeg.init(app)
        ready = true
    }

    private fun installRuntime(app: Context) {
        val prefs = app.getSharedPreferences("runtime", Context.MODE_PRIVATE)
        val root = File(app.noBackupFilesDir, YoutubeDL.baseName)
        val dir = File(root, YoutubeDL.ytdlpDirName)
        val binary = File(dir, YoutubeDL.ytdlpBin)
        if (prefs.getString("version", null) == VERSION && binary.length() == EXPECTED_BYTES) return
        check(dir.mkdirs() || dir.isDirectory)
        val temp = File(dir, "yt-dlp.tmp")
        try {
            app.resources.openRawResource(R.raw.ytdlp).use { input ->
                temp.outputStream().use { out -> check(input.copyTo(out) == EXPECTED_BYTES) }
            }
            check(temp.renameTo(binary))
            prefs.edit { putString("version", VERSION) }
        } finally {
            temp.delete()
        }
    }

    suspend fun list(context: Context, url: String, onRow: (String) -> Unit) =
        runInterruptible(Dispatchers.IO) {
            warm(context)
            val request = DownloadRequests.list(url)
            YoutubeDL.execute(request, UUID.randomUUID().toString(), false) { _, _, line -> onRow(line) }
            Unit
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

    suspend fun download(context: Context, t: Transfer, dir: File, report: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            warm(context)
            if (t.bytes > dir.usableSpace / 2) {
                throw UserProblem("Недостаточно памяти для видео и временного файла.")
            }
            val json = if (t.selector == "auto") null else cache.take(t.url)
            val metadata = json?.let { File(dir, "metadata.json") }
            try {
                if (metadata != null) metadata.writeText(requireNotNull(json))
                fetch(t, dir, metadata, report)
            } catch (e: YoutubeDLException) {
                // A previously inspected media URL may expire while the transfer is queued.
                if (metadata == null || !e.message.orEmpty().contains("403")) throw e
                fetch(t, dir, null, report)
            } finally {
                metadata?.delete()
            }
            DownloadRequests.output(dir)
        }

    private suspend fun fetch(t: Transfer, dir: File, metadata: File?, report: (Int) -> Unit) {
        val request = DownloadRequests.download(t, dir, metadata)
        runInterruptible {
            YoutubeDL.execute(request, t.id, false) { progress, _, line ->
                when {
                    line.startsWith("[Merger]") -> report(-2)
                    progress >= 0 && line.startsWith("[download]") -> report(progress.toInt().coerceIn(0, 100))
                }
            }
        }
    }
}
