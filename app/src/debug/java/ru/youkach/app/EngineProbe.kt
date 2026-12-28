package ru.youkach.app

import android.app.Instrumentation
import android.os.Bundle
import android.media.MediaExtractor
import android.media.MediaFormat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.net.ServerSocket
import java.net.InetAddress
import kotlin.concurrent.thread
import java.io.File


// Debug-only end-to-end check with two local tracks. The production URL validator stays unchanged.
class EngineProbe: Instrumentation() {
    private var large = false
    private var audioChecks = false
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        audioChecks = arguments?.getString("mode") == "audio"
        large = arguments?.getString("resolution") == "8k"
        start()
    }
    override fun onStart() {
        val app=targetContext
        val tmp=File(app.cacheDir,"qa").apply { deleteRecursively();mkdirs() }
        val server=ServerSocket(0,8,InetAddress.getByName("127.0.0.1"))
        val result=Bundle()
        var step="init"
        try {
            val fixture = File(app.cacheDir, "youkach-test-8k.mp4")
            val height = if (large) 4320 else 180
            val movie = if (large) {
                check(fixture.length() in 1..16_777_216L)
                fixture.readBytes()
            } else app.assets.open("check.mp4").use { it.readBytes() }
            val audio = app.assets.open("check.m4a").use { it.readBytes() }
            thread(isDaemon=true) {
                while(!server.isClosed) {
                    val socket=runCatching { server.accept() }.getOrNull() ?: break
                    socket.use { s ->
                        val reader=s.getInputStream().bufferedReader()
                        val line=reader.readLine().orEmpty()
                        while(!reader.readLine().isNullOrEmpty()) { }
                        val data = when {
                            "/mix.mp4" in line -> File(tmp, "clip.mp4").readBytes()
                            "m4a" in line -> audio
                            else -> movie
                        }
                        val out=s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: video/mp4\r\nContent-Length: ${data.size}\r\n\r\n".toByteArray())
                        out.write(data)
                    }
                }
            }
            Engine.warm(app)
            val version=YoutubeDL.execute(YoutubeDLRequest(emptyList()).addOption("--version"),null,false,null).out.trim()
            result.putString("engine",version)
            check(version==Engine.VERSION)
            step="merge"
            val base="http://127.0.0.1:${server.localPort}"
            val info=File(tmp,"info.json").apply {
                writeText("""{"id":"local","title":"Smoke","extractor":"generic","extractor_key":"Generic","webpage_url":"$base","formats":[{"format_id":"v","url":"$base/check.mp4","ext":"mp4","vcodec":"avc1","acodec":"none","height":$height},{"format_id":"a","url":"$base/check.m4a","ext":"m4a","vcodec":"none","acodec":"mp4a"}]}""")
            }
            val url = "https://www.youtube.com/watch?v=BaW_jenozKc"
            val option = parseVideo(url, info.readText()).preferred(0)
            check(option.selector == "v+a" && !option.silent)
            val task = Transfer(url, "YouKach-test", option.selector, option.quality, option.ext, option.bytes)
            val request = DownloadRequests.download(task, tmp, info)
            val started = android.os.SystemClock.elapsedRealtime()
            val reader = ProgressReader(task)
            val samples = mutableListOf<DownloadProgress>()
            YoutubeDL.execute(request, task.id, false) { _, _, line -> reader.accept(line)?.let(samples::add) }
            step="bytes"
            val total = movie.size.toLong() + audio.size
            val last = samples.last()
            check(last.merging && last.downloaded == total && last.total == total)
            check(samples.zipWithNext().all { (a,b) -> a.downloaded <= b.downloaded })
            check(samples.any { it.downloaded in 1 until total && it.percent < 100 })
            result.putLong("received_bytes", last.downloaded)
            result.putInt("progress_samples", samples.size)
            result.putLong("fetch_ms", android.os.SystemClock.elapsedRealtime() - started)
            val combined = DownloadRequests.output(tmp)
            step="tracks"
            val parser=MediaExtractor()
            parser.setDataSource(combined.absolutePath)
            val types=(0 until parser.trackCount).map { parser.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ?: "" }
            if (large) {
                val track = parser.getTrackFormat(types.indexOfFirst { it.startsWith("video/") })
                check(track.getInteger(MediaFormat.KEY_HEIGHT) == 4320)
                check(track.getInteger(MediaFormat.KEY_WIDTH) == 7680)
                result.putString("resolution", "7680x4320")
            }
            parser.release()
            check(types.any { it.startsWith("video") } && types.any { it.startsWith("audio") })
            result.putString("tracks",types.joinToString())
            if (audioChecks) {
                step = "audio"
                check(!large && android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
                val mux = """{"id":"local","title":"Smoke","extractor":"generic","extractor_key":"Generic","webpage_url":"$base","formats":[{"format_id":"mix","url":"$base/mix.mp4","ext":"mp4","vcodec":"avc1","acodec":"mp4a","height":180}]}"""
                testSound(tmp, task, info.readText(), mux, result)
            }
            step="publish"
            if(android.os.Build.VERSION.SDK_INT>=29){
                val (uri,len)=saveVideo(app,combined,task)
                try {
                    val bytes = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    check(bytes.size.toLong() == len && bytes.contentEquals(combined.readBytes()))
                    result.putLong("published_bytes", len)
                }
                finally { app.contentResolver.delete(uri,null,null) }
            }
            result.putString("check","PASS")
        } catch(e: Exception) {
            result.putString("check","FAILED $step: "+e.stackTraceToString().take(1750))
        } finally { server.close();tmp.deleteRecursively() }
        finish(if(result.getString("check")=="PASS") -1 else 1,result)
    }

    private fun testSound(root: File, original: Transfer, tracks: String, mux: String, result: Bundle) {
        val app = targetContext
        val expected = original.copy(selector = AUDIO_SELECTOR, quality = 0, ext = "m4a", bytes = 0)
        val mp3 = expected.copy(selector = AUDIO_MP3_SELECTOR, ext = "mp3")
        val audio = app.assets.open("check.m4a").use { it.readBytes() }
        val originalMp3 = app.assets.open("check.mp3").use { it.readBytes() }
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val same = File(root, "unchanged").apply { mkdir() }
            val ready = File(same, "clip.mp3").apply { writeBytes(originalMp3) }
            val untouched = AudioConversion.finish(app, mp3, ready) { error("Already MP3") }
            check(untouched == ready && untouched.readBytes().contentEquals(originalMp3))
            result.putString("mp3Copy", "PASS")
            for ((name, task, json) in listOf(Triple("aac",expected,tracks), Triple("mux",expected,mux),
                    Triple("mp3",mp3,tracks), Triple("videoMp3",mp3,mux))) {
                result.putString("phase", name)
                val dir = File(root, name).apply { mkdir() }
                val meta = File(dir, "test.json").apply { writeText(json) }
                val samples = mutableListOf<DownloadProgress>()
                Engine.fetch(task, dir, meta) { samples.add(it) }
                val source = AudioSource.complete(dir)
                check(AudioSource.cached(dir) == source)
                if (json == tracks) check(source.readBytes().contentEquals(audio))
                if (name == "aac") {
                    val parser = MediaExtractor()
                    try {
                        parser.setDataSource(source.absolutePath)
                        parser.selectTrack(0)
                        check(parser.sampleTrackIndex == 0)
                        result.putString("firstFrame", "${source.extension} ${parser.sampleTime}us")
                    } finally { parser.release() }
                }
                val output = AudioConversion.finish(app, task, source) {
                    result.putString("encoding", it.conversion)
                    samples.add(it)
                }
                check(output.isFile && output.extension == task.ext && source.isFile)
                if (output != source) check(samples.last().conversion == task.ext.uppercase())
                val cached = Engine.download(app, task, dir) { error("Retry must not fetch") }
                check(output == cached)
                if (name == "aac") check(output.readBytes().contentEquals(audio))
                val stream = MediaExtractor()
                try {
                    stream.setDataSource(output.absolutePath)
                    check(stream.trackCount == 1)
                    val format = stream.getTrackFormat(0)
                    val codec = format.getString(MediaFormat.KEY_MIME)
                    check(codec == if (task.isMp3) "audio/mpeg" else "audio/mp4a-latm")
                    check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == 44100)
                    check(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
                    val duration = format.getLong(MediaFormat.KEY_DURATION)
                    check(duration in 1800000L..2300000L)
                    if (task.isMp3) check(output.length() in 78000L..87000L)
                    result.putString(name, "$codec 44100 Hz mono ${duration}us ${output.length()}B")
                } finally { stream.release() }
            }
            val bad = File(root, "broken").apply { mkdir() }
            val input = File(bad,"clip.mp4").apply { writeBytes(ByteArray(512)) }
            AudioSource.complete(bad)
            val failure = runCatching { AudioConversion.finish(app, mp3, input) {} }
            check(failure.isFailure && AudioSource.cached(bad) == input && !File(bad,"audio.tmp").exists())
            result.putString("retrySource","PASS")
        }
    }
}
