package ru.youkach.app

import java.io.IOException
import java.nio.file.*
import java.util.concurrent.*
import org.json.JSONObject

/** Metadata only, with bounded collection samples. No account, title, raw URL or error body in reports. */
private class Sampled : RuntimeException()
private fun classify(e: Exception): String {
    val msg = e.message.orEmpty().lowercase()
    val status = httpStatus(msg)
    return when {
        "proxy" in msg || "tunnel" in msg -> "proxy_refused"
        status == 403 || "forbidden" in msg -> "http_403"
        status == 404 -> "http_404"
        status == 503 -> "http_503"
        status == 429 -> "http_429"
        "certificate" in msg || "pkix" in msg -> "certificate"
        "unsupported" in msg -> "unsupported"
        "timeout" in msg || "timed out" in msg -> "timeout"
        "пуст" in msg || "нет доступных" in msg || "не найдены" in msg -> "empty"
        "доступ" in msg || "открыла" in msg -> "unavailable"
        "часть списка" in msg -> "partial"
        e is IOException -> "network_or_extractor"
        else -> "metadata_error"
    }
}

fun main(args: Array<String>) {
    useSystemNetwork()
    val work = Path.of(args.first())
    val tools = Tools(Path.of("bin").toAbsolutePath())
    val cases = Files.readAllLines(work.resolve("links.tsv"))
    val pool = Executors.newFixedThreadPool(2)
    val timer = Executors.newScheduledThreadPool(1)
    val reports = cases.map { record ->
        pool.submit<JSONObject> {
            val (key, address) = record.split('\t')
            val link = Links.extract(address)
            val summary = JSONObject().put("case", key)
            if (link == null) return@submit summary.put("status","unrecognized")
            val stop = Stop()
            val timeout = timer.schedule({ stop.cancel() },60,TimeUnit.SECONDS)
            var seen = 0
            try {
                if (Links.collection(link)) {
                    tools.catalog(link,work,stop) { _,entries ->
                        seen += entries.size
                        if (seen >= 2) throw Sampled()
                    }
                    summary.put("status","metadata")
                } else {
                    val video = tools.inspect(link,work,stop)
                    summary.put("status","metadata").put("formats",video.options.size)
                }
            } catch (_: Sampled) {
                summary.put("status","sample")
            } catch (e: Exception) {
                summary.put("status", if (timeout.isDone) "timeout" else classify(e))
            } finally { timeout.cancel(false) }
            if (Links.collection(link)) summary.put("rows_checked",minOf(2,seen))
            summary
        }
    }
    pool.shutdown()
    val data = reports.map { it.get() }
    timer.shutdownNow()
    val result = JSONObject().put("os",System.getProperty("os.name")).put("media",false)
        .put("checks",data).put("counts",data.groupingBy { it.getString("status") }.eachCount())
    Files.writeString(Path.of(args[1]),result.toString(2)+"\n")
    println(result.get("counts"))
}
