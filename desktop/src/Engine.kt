package ru.youkach.app

import java.io.IOException
import java.nio.file.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.json.JSONTokener

internal val windows = System.getProperty("os.name").startsWith("Windows")
internal class Stop {
    private val stopped = AtomicBoolean()
    @Volatile private var running: Process? = null
    fun check() { if (stopped.get() || Thread.currentThread().isInterrupted) throw InterruptedException() }
    fun attach(process: Process) {
        running = process
        if (stopped.get()) cancel()
    }
    fun detach() { running = null }
    fun cancel() {
        stopped.set(true)
        running?.let { process ->
            process.descendants().use { tree -> tree.toList().asReversed().forEach { it.destroyForcibly() } }
            process.destroyForcibly()
        }
    }
}

internal data class Ready(val file: Path, val title: String)

internal open class Tools(val bin: Path) {
    fun tool(name: String) = bin.resolve(name + if (windows) ".exe" else "").toAbsolutePath().toString()
    private val template by lazy { javaClass.getResourceAsStream("/row.txt")!!.bufferedReader().use { it.readText() } }
    internal open fun source(url: String): List<String> {
        require(url == Links.extract(url))
        return listOf("--", url)
    }

    private fun execute(command: List<String>, dir: Path, stop: Stop, line: (String) -> Unit) {
        stop.check()
        val builder = ProcessBuilder(command).directory(dir.toFile())
        builder.environment()["PYTHONUTF8"] = "1"
        if (command.first() == tool("yt-dlp")) configureDownloadTrust(builder.environment())
        val process = builder.start()
        process.outputStream.close()
        stop.attach(process)
        var problem = ""
        val stderr = Thread.startVirtualThread {
            runCatching {
                process.errorStream.bufferedReader().useLines { stream ->
                    stream.forEach { if (it.contains("ERROR") || problem.isBlank()) problem = it.take(1000) }
                }
            }
        }
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { stop.check(); line(it) }
            }
            val code = process.waitFor()
            stderr.join()
            stop.check()
            if (code != 0) throw IOException(problem)
        } finally {
            if (process.isAlive) stop.cancel()
            stop.detach()
        }
    }

    private fun run(url: String, args: List<String>, dir: Path, stop: Stop, line: (String) -> Unit) {
        val base = listOf(tool("yt-dlp"), "--ignore-config", "--no-plugin-dirs", "--no-warnings",
            "--no-cache-dir", "--compat-options", "no-certifi", "--encoding", "utf-8", "--socket-timeout", "18", "--retries", "2",
            "--extractor-retries", "1", "--ffmpeg-location", bin.toAbsolutePath().toString(),
            "--js-runtimes", "deno:" + tool("deno"), if (Links.collection(url)) "--yes-playlist" else "--no-playlist")
        execute(base + args + source(url), dir, stop, line)
    }

    fun inspect(url: String, dir: Path, stop: Stop): Video {
        require(!Links.collection(url))
        var result: Video? = null
        run(url, listOf("--skip-download", "--dump-single-json"), dir, stop) { data ->
            if (data.startsWith("{")) {
                if (data.length > 32 * 1024 * 1024) throw UserProblem("Слишком большой ответ площадки.")
                result = parseVideo(url, data)
            }
        }
        return result ?: throw UserProblem("Не получилось получить список форматов.")
    }

    fun catalog(url: String, dir: Path, stop: Stop, emit: (String, List<Entry>) -> Unit) {
        require(Links.collection(url))
        val batch = ArrayList<Entry>(256)
        var name = ""
        var delivered = 0
        fun flush() {
            if (batch.isEmpty()) return
            stop.check()
            // A subscriber may stop after a sample or cancel a page. Do not replay that page
            // from finally or mask its exception with a subsequent stop.check().
            val page = batch.toList()
            batch.clear()
            emit(name, page)
            delivered += page.size
        }
        fun read(row: String) {
            stop.check()
            val (heading, item) = parseEntry(row, url) ?: return
            if (name.isBlank()) name = heading
            batch.add(item)
            if (delivered == 0 || batch.size >= if (delivered < 256) 20 else 256) flush()
        }
        try {
            if (PublicCollections.handles(url)) runBlocking { PublicCollections.list(url, ::read) }
            else run(url, listOf("--flat-playlist", "--lazy-playlist", "--skip-download", "--print", template), dir, stop, ::read)
        } finally { flush() }
        if (delivered == 0) throw UserProblem("В открытой части списка видео не найдены.")
    }

    fun download(t: Transfer, stop: Stop, report: (DownloadProgress) -> Unit): Ready {
        require(!Links.collection(t.url) && validSelection(t.selector) && t.ext in videoTypes)
        val work = workFolder(t)
        if (!Files.exists(work, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(work)
        require(Files.isDirectory(work, LinkOption.NOFOLLOW_LINKS) && work.toRealPath() == work)
        Files.list(work).use { paths ->
            require(paths.allMatch { it.fileName.toString().startsWith("clip.") && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) })
        }
        val signature = Resume.expected(work.toFile())
        val auto = t.selector == "auto"
        val options = buildList {
            if (t.url.startsWith("https://my.mail.ru/")) addAll(listOf(
                "--replace-in-metadata","video:url","^http://","https://",
                "--replace-in-metadata","video:protocol","^http$","https"))
            addAll(listOf("-f", Resume.selector(t, signature),
                "--merge-output-format", if (auto) "mp4/webm/mkv" else t.ext))
        }
        if (signature != null) {
            val fresh = mutableListOf<String>()
            run(t.url, options + listOf("--simulate","--print",Resume.SIGNATURE), work, stop) {
                if (it.startsWith("YK1|")) fresh.add(it)
            }
            Resume.verify(signature, fresh.singleOrNull())
        }
        val args = options + listOf(
                "--print-to-file","before_dl:" + Resume.SIGNATURE,Resume.FILE,
                "--newline","--progress","--no-simulate","--continue","--print",ProgressReader.PLAN,
                "--print","before_dl:YKTITLE|%(title)j","--progress-template",ProgressReader.BYTES,
                "--match-filter","!is_live","--concurrent-fragments","4","--progress-delta","0.35",
                "--abort-on-unavailable-fragments","-o","clip.%(ext)s")
        var name = t.title
        val reader = ProgressReader(t)
        run(t.url, args, work, stop) { line ->
            if (line.startsWith("YKTITLE|")) {
                val value = runCatching { JSONTokener(line.substringAfter('|')).nextValue() as? String }.getOrNull()
                if (!value.isNullOrBlank()) name = displayTitle(value)
            } else reader.accept(line)?.let(report)
        }
        val file = Files.list(work).use { stream ->
            stream.filter { it.fileName.toString().substringBeforeLast('.') == "clip" &&
                it.fileName.toString().substringAfterLast('.') in videoTypes &&
                Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && Files.size(it) > 0 }.toList().singleOrNull()
        } ?: throw UserProblem("Видео не сохранено. Проверьте доступность и выбранное качество.")
        var valid = false
        execute(listOf(tool("ffprobe"), "-v", "error", "-protocol_whitelist", "file",
            "-select_streams", "v:0", "-show_entries", "stream=codec_type", "-of", "csv=p=0",
            file.fileName.toString()), work, stop) { if (it.trim() == "video") valid = true }
        if (!valid) throw UserProblem("В полученном файле нет видеодорожки.")
        return Ready(file, name)
    }

    fun preview(file: Path, output: Path, stop: Stop) {
        execute(listOf(tool("ffmpeg"), "-nostdin", "-v", "error", "-protocol_whitelist", "file",
            "-i", file.toString(), "-frames:v", "1", "-vf", "scale=320:180:force_original_aspect_ratio=increase,crop=320:180",
            "-threads", "1", "-y", output.toString()), output.parent, stop) {}
    }
}

private val reservedFile = Regex("(?i)^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?$")
internal fun publish(t: Transfer, ready: Ready): Path {
    val dir = workFolder(t)
    val from = ready.file
    require(from.parent == dir && dir.toRealPath() == dir && Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS))
    val ext = from.fileName.toString().substringAfterLast('.')
    require(ext in videoTypes)
    val stem = cleanName(ready.title).let { if (reservedFile.matches(it)) "_$it" else it }
    for (n in 0..10000) {
        val suffix = if (n == 0) "" else " ($n)"
        val dest = dir.parent.resolve("$stem$suffix.$ext")
        try { return Files.move(from, dest) } catch (_: FileAlreadyExistsException) { continue }
    }
    throw UserProblem("Слишком много одноимённых файлов в папке.")
}
