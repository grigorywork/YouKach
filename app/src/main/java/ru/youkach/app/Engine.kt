package ru.youkach.app

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.ffmpeg.FFmpeg
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

object Engine {
    @Volatile private var ready = false

    @Synchronized private fun prepare(context: Context) {
        if (ready) return
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("runtime", Context.MODE_PRIVATE)
        val version = "2026.12.12"
        // The wrapper only copies its raw resource on first install. Replace old copies on upgrade.
        if (prefs.getString("version", null) != version) {
            val dir = File(app.noBackupFilesDir, "${YoutubeDL.baseName}/${YoutubeDL.ytdlpDirName}").apply { mkdirs() }
            val temp = File(dir, "yt-dlp.tmp")
            app.resources.openRawResource(R.raw.ytdlp).use { input -> temp.outputStream().use { input.copyTo(it) } }
            check(temp.renameTo(File(dir, YoutubeDL.ytdlpBin)))
            prefs.edit().putString("version",version).apply()
        }
        YoutubeDL.init(app)
        FFmpeg.init(app)
        ready = true
    }

    private val cache = java.util.concurrent.ConcurrentHashMap<String,Pair<Long,String>>()
    fun warm(context: Context) { prepare(context.applicationContext) }

    suspend fun list(context: Context,url: String, onRow:(String)->Unit) = runInterruptible(Dispatchers.IO) {
        prepare(context)
        val r=request(url).addOption("--flat-playlist").addOption("--lazy-playlist")
            .addOption("--skip-download").addOption("--print","%(.{id,title,duration,playlist_title,availability,live_status})j")
        YoutubeDL.execute(r,UUID.randomUUID().toString(),false) { _,_,line -> onRow(line) }
        Unit
    }

    private fun request(url: String, cached: File?=null): YoutubeDLRequest {
        require(Links.extract(url) == url)
        return (if (cached==null) YoutubeDLRequest(url) else YoutubeDLRequest(emptyList()).addOption("--load-info-json",cached.absolutePath))
            .addOption("--ignore-config").addOption(if (Links.collection(url)) "--yes-playlist" else "--no-playlist").addOption("--no-warnings")
            .addOption("--socket-timeout",15).addOption("--retries",2).addOption("--extractor-retries",1)
    }

    suspend fun inspect(context: Context, url: String) = withContext(Dispatchers.IO) {
        prepare(context)
        withTimeoutOrNull(90000L) {
            runInterruptible {
                val r = request(url).addOption("--dump-single-json").addOption("--skip-download")
                val result = YoutubeDL.execute(r, UUID.randomUUID().toString(), false, null)
                val video=parseVideo(url,result.out)
                if(cache.size>=2) cache.clear()
                if(result.out.length<3_000_000) cache[url]=android.os.SystemClock.elapsedRealtime() to result.out
                video
            }
        } ?: throw UserProblem("Площадка долго не отвечает. Повторите попытку.")
    }

    suspend fun download(context: Context, t: Transfer, dir: File, report: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        prepare(context)
        if (t.bytes > 0 && dir.usableSpace < t.bytes * 2) throw UserProblem("Недостаточно памяти для видео и временного файла.")
        val auto=t.selector=="auto"
        val selector=if(auto) autoSelector(t.quality) else t.selector
        val cached=cache.remove(t.url)?.takeIf { !auto && android.os.SystemClock.elapsedRealtime()-it.first < 90_000L }
            ?.let { File(dir,"metadata.json").apply { writeText(it.second) } }
        suspend fun fetch(meta:File?) = runInterruptible {
            val req=request(t.url,meta).addOption("-f",selector).addOption("--merge-output-format", if(auto) "mp4/webm/mkv" else t.ext)
                .addOption("--newline").addOption("--no-simulate").addOption("--progress")
                .addOption("--match-filter","!is_live").addOption("--concurrent-fragments",4)
                .addOption("--progress-delta","0.4").addOption("--abort-on-unavailable-fragments")
                .addOption("-o",File(dir,"clip.%(ext)s").absolutePath)
            YoutubeDL.execute(req,t.id,false) { progress,_,line ->
                when {
                    line.startsWith("[Merger]") -> report(-2)
                    progress >= 0 && line.startsWith("[download]") -> report(progress.toInt().coerceIn(0,100))
                }
            }
        }
        try { fetch(cached) }
        catch(e: com.yausername.youtubedl_android.YoutubeDLException) {
            if(cached==null || !e.message.orEmpty().contains("403")) throw e
            fetch(null)
        } finally { cached?.delete() }
        val file=dir.listFiles()?.singleOrNull { it.nameWithoutExtension=="clip" && it.extension in listOf("mp4","webm","mkv","mov") }
        if(file==null || file.length()==0L) throw UserProblem("Видео не получено. Проверьте ссылку ещё раз.")
        file
    }
}
