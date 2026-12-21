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
import kotlinx.coroutines.runBlocking

// Debug-only end-to-end check with two local tracks. The production URL validator stays unchanged.
class EngineProbe: Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments);start() }
    override fun onStart() {
        val app=targetContext
        val tmp=File(app.cacheDir,"qa").apply { deleteRecursively();mkdirs() }
        val server=ServerSocket(0,8,InetAddress.getByName("127.0.0.1"))
        val result=Bundle()
        var step="init"
        try {
            thread(isDaemon=true) {
                while(!server.isClosed) {
                    val socket=runCatching { server.accept() }.getOrNull() ?: break
                    socket.use { s ->
                        val reader=s.getInputStream().bufferedReader()
                        val line=reader.readLine().orEmpty()
                        while(!reader.readLine().isNullOrEmpty()) { }
                        val data=app.assets.open(if("m4a" in line) "check.m4a" else "check.mp4").use { it.readBytes() }
                        val out=s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: video/mp4\r\nContent-Length: ${data.size}\r\n\r\n".toByteArray())
                        out.write(data)
                    }
                }
            }
            Engine.warm(app)
            val version=YoutubeDL.execute(YoutubeDLRequest(emptyList()).addOption("--version"),null,false,null).out.trim()
            result.putString("engine",version)
            check(version=="2026.12.12")
            step="merge"
            val base="http://127.0.0.1:${server.localPort}"
            val info=File(tmp,"info.json").apply {
                writeText("""{"id":"local","title":"Smoke","extractor":"generic","extractor_key":"Generic","webpage_url":"$base","formats":[{"format_id":"v","url":"$base/check.mp4","ext":"mp4","vcodec":"avc1","acodec":"none","height":180},{"format_id":"a","url":"$base/check.m4a","ext":"m4a","vcodec":"none","acodec":"mp4a"}]}""")
            }
            val combined=File(tmp,"clip.mp4")
            val r=YoutubeDLRequest(emptyList()).addOption("--load-info-json",info.absolutePath).addOption("-f","v+a")
                .addOption("--no-simulate").addOption("--match-filter","!is_live").addOption("--merge-output-format","mp4").addOption("-o",combined.absolutePath)
            YoutubeDL.execute(r,"probe",false,null)
            step="tracks"
            val parser=MediaExtractor()
            parser.setDataSource(combined.absolutePath)
            val types=(0 until parser.trackCount).map { parser.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ?: "" }
            parser.release()
            check(types.any { it.startsWith("video") } && types.any { it.startsWith("audio") })
            result.putString("tracks",types.joinToString())
            step="publish"
            if(android.os.Build.VERSION.SDK_INT>=29){
                val task=Transfer("https://www.youtube.com/watch?v=BaW_jenozKc","YouKach-test","v+a",180,"mp4",combined.length())
                val (uri,len)=saveVideo(app,combined,task)
                try { check(app.contentResolver.openInputStream(uri)!!.use { it.readBytes().size.toLong() }==len) }
                finally { app.contentResolver.delete(uri,null,null) }
            }
            result.putString("check","PASS")
        } catch(e: Exception) {
            result.putString("check","FAILED $step: "+e.stackTraceToString().take(1750))
        } finally { server.close();tmp.deleteRecursively() }
        finish(if(result.getString("check")=="PASS") -1 else 1,result)
    }
}
