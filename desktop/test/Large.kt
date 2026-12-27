package ru.youkach.app

import java.nio.file.*
import org.json.JSONObject

/** A loopback-only fixture in the test JAR. Uses the same process, progress and publication code as the app. */
fun main(args: Array<String>) {
    val temp = Path.of(args[0]).toRealPath()
    val tools = object : Tools(Path.of("bin").toAbsolutePath()) {
        override fun source(url: String) = listOf("--no-clean-info-json", "--load-info-json", temp.resolve("sample.json").toString())
    }
    val job = Transfer(Links.WATCH+"abcdefghijk","8K","8k",4320,"mp4",args[1].toLong(),folder=temp.toString())
    var high = 0L
    var samples = 0
    var speed = false
    val clip = tools.download(job,Stop()) { p ->
        check(p.downloaded >= high)
        high = p.downloaded
        if (p.bytesPerSecond > 0) speed = true
        samples++
    }
    val path = publish(job,clip)
    check(Files.size(path)==job.bytes && high==job.bytes)
    check(path.fileName.toString()=="8K.mp4")
    tools.preview(path,temp.resolve("preview.jpg"),Stop())
    check(Files.size(temp.resolve("preview.jpg"))>0)
    val report = JSONObject().put("samples",samples).put("max_bytes",high).put("speed_received",speed)
        .put("monotonic",true).put("preview",true)
    Files.writeString(temp.resolve("progress.json"),report.toString())
}
