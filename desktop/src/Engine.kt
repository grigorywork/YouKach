package ru.youkach.app

import java.io.IOException
import java.nio.file.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.json.JSONTokener

internal val windows = System.getProperty("os.name").startsWith("Windows")
internal class Stop {
    private val stopped = AtomicBoolean()
    private var running: Process? = null
    fun check() { if (stopped.get() || Thread.currentThread().isInterrupted) throw InterruptedException() }
    @Synchronized fun attach(process: Process) {
        running = process
        if (stopped.get()) terminate(process)
    }
    @Synchronized fun detach() { running = null }
    @Synchronized fun cancel() {
        if (stopped.compareAndSet(false,true)) running?.let(::terminate)
    }

    private fun terminate(process: Process) {
        // Let the one-file launcher reap its worker and remove its extraction directory.
        // The watchdog bounds cancellation even if the launcher fails to notice the exit.
        val children = process.descendants().use { it.toList().asReversed() }
        children.forEach { it.destroyForcibly() }
        if (children.isEmpty()) process.destroyForcibly()
        else Thread.startVirtualThread {
            if (!process.waitFor(1500,TimeUnit.MILLISECONDS)) {
                process.descendants().use { tree -> tree.forEach { it.destroyForcibly() } }
                process.destroyForcibly()
            }
        }
    }
}

internal data class Ready(val file: Path, val title: String)

private val Transfer.convertedName get() = "clip.audio.$ext"
private val Transfer.audioCodec get() = if (isMp3) "mp3" else "aac"

internal open class Tools(val bin: Path) {
    fun tool(name: String) = bin.resolve(name + if (windows) ".exe" else "").toAbsolutePath().toString()
    private val template by lazy { javaClass.getResourceAsStream("/row.txt")!!.bufferedReader().use { it.readText() } }
    internal open fun source(url: String): List<String> {
        require(url == Links.extract(url))
        return listOf("--", url)
    }

    private fun execute(command: List<String>, dir: Path, stop: Stop, temp: Path? = null, line: (String) -> Unit) {
        stop.check()
        val builder = ProcessBuilder(command).directory(dir.toFile())
        builder.environment()["PYTHONUTF8"] = "1"
        if (temp != null) {
            val env = builder.environment()
            configureDownloadTrust(env)
            for (key in listOf("TMPDIR","TEMP","TMP")) env[key] = temp.toString()
        }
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
            if (process.isAlive) {
                stop.cancel()
                // A failed reader or an interrupted thread must not release a still-running writer.
                process.onExit().join()
            }
            stop.detach()
        }
    }

    private fun run(url: String, args: List<String>, dir: Path, stop: Stop, line: (String) -> Unit) {
        val base = listOf(tool("yt-dlp"), "--ignore-config", "--no-plugin-dirs", "--no-remote-components", "--no-warnings",
            "--no-cache-dir", "--compat-options", "no-certifi", "--encoding", "utf-8", "--socket-timeout", "18", "--retries", "2",
            "--extractor-retries", "1", "--ffmpeg-location", bin.toAbsolutePath().toString(),
            "--js-runtimes", "deno:" + tool("deno"), if (Links.collection(url)) "--yes-playlist" else "--no-playlist")
        val command = base + args + source(url)
        stop.check()
        // The launcher may be stopped even before its child starts. Only remove our own random
        // directory, never matching _MEI* in the user's shared temp folder.
        val temp = Files.createTempDirectory("youkach-tool-").toAbsolutePath()
        try {
            execute(command, dir, stop, temp, line)
        } finally {
            runCatching {
                Files.walk(temp).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
            }
        }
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
            runBlocking {
                PublicCollections.list(url, ::read, check = stop::check) { emit ->
                    run(url, listOf("--flat-playlist", "--lazy-playlist", "--skip-download", "--print", template), dir, stop, emit)
                }
            }
        } finally { flush() }
        if (delivered == 0) throw UserProblem("В открытой части списка видео не найдены.")
    }

    fun download(t: Transfer, stop: Stop, checkpoint: AudioCheckpoint? = null,
                 report: (DownloadProgress) -> Unit): Ready {
        stop.check()
        require(Links.extract(t.url) == t.url && !Links.collection(t.url) && t.validOutput())
        val work = privateDirectory(workFolder(t))
        Files.list(work).use { paths ->
            if (!paths.allMatch { it.fileName.toString().startsWith("clip.") && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }) {
                if (t.isAudio) throw changedAudio()
                throw UserProblem("Проверьте папку незавершённой загрузки.")
            }
        }
        // A killed encoder may leave a partial output. Keep the original media for --continue.
        if (t.isAudio) Files.deleteIfExists(work.resolve(t.convertedName))
        val saved = checkpoint?.saved
        val raw = if (t.isAudio && saved != null) {
            Ready(mediaFile(work, audioSources) ?: throw changedAudio(), t.title)
        } else fetch(t, work, stop, report)
        if (t.isAudio) {
            val file = raw.file
            // Only a completed single source is eligible for reuse. Never bless a .part or a fragment.
            Files.list(work).use { paths ->
                if (paths.anyMatch { it != file && it.fileName.toString() != Resume.FILE }) throw changedAudio()
            }
            val input = AudioInput(file)
            val proof = checkpoint?.let { input.proof(t,stop) }
            if (saved != null && saved != proof) throw changedAudio()
            val sound = inspectAudio(file,stop)
            input.check()
            if (proof != null && saved == null) checkpoint.save(raw.title,proof)
            val result = audioFile(t,file,sound,stop,report)
            input.check()
            return Ready(result,raw.title)
        }
        var valid = false
        execute(listOf(tool("ffprobe"), "-v", "error", "-protocol_whitelist", "file",
            "-select_streams", "v:0", "-show_entries", "stream=codec_type", "-of", "csv=p=0",
            raw.file.fileName.toString()), work, stop) { if (it.trim() == "video") valid = true }
        if (!valid) throw UserProblem("В полученном файле нет видеодорожки.")
        return raw
    }

    private fun mediaFile(work: Path, allowed: Set<String>) = Files.list(work).use { stream ->
        stream.filter { it.fileName.toString().substringBeforeLast('.') == "clip" &&
            it.fileName.toString().substringAfterLast('.') in allowed &&
            Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && Files.size(it) > 0 }.toList().singleOrNull()
    }

    private fun fetch(t: Transfer, work: Path, stop: Stop, report: (DownloadProgress) -> Unit): Ready {
        val signature = Resume.expected(work.toFile())
        // A final file without a trusted DB proof must not be accepted as "already downloaded".
        val replace = t.isAudio && mediaFile(work,audioSources) != null
        val auto = t.selector == "auto"
        val options = buildList {
            if (t.url.startsWith("https://my.mail.ru/")) addAll(listOf(
                "--replace-in-metadata","video:url","^http://","https://",
                "--replace-in-metadata","video:protocol","^http$","https"))
            addAll(listOf("-f", Resume.selector(t, signature)))
            if (!t.isAudio) addAll(listOf("--merge-output-format", if (auto) "mp4/webm/mkv" else t.ext))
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
                "--newline","--progress","--no-simulate",if (replace) "--force-overwrites" else "--continue","--print",ProgressReader.PLAN,
                "--print","before_dl:YKTITLE|%(title)j","--progress-template",ProgressReader.BYTES,
                "--match-filter","!is_live","--concurrent-fragments","4","--progress-delta","0.35",
                "--abort-on-unavailable-fragments","-o","clip.%(ext)s") +
            if (t.isAudio) listOf("--print","after_move:YKFILE|%(filepath)j") else emptyList()
        var name = t.title
        var completed: Path? = null
        val reader = ProgressReader(t)
        try {
            run(t.url, args, work, stop) { line ->
                if (line.startsWith("YKTITLE|")) {
                    val value = runCatching { JSONTokener(line.substringAfter('|')).nextValue() as? String }.getOrNull()
                    if (!value.isNullOrBlank()) name = displayTitle(value).ifBlank { t.title }
                } else if (line.startsWith("YKFILE|")) {
                    val path = JSONTokener(line.substringAfter('|')).nextValue() as String
                    completed = work.resolve(path).normalize()
                } else reader.accept(line)?.let(report)
            }
        } catch (e: IOException) {
            if (t.isAudio && e.message.orEmpty().contains("requested format is not available",ignoreCase=true))
                throw UserProblem("У этой записи нет доступной аудиодорожки.")
            throw e
        }
        val file = mediaFile(work,if (t.isAudio) audioSources else videoTypes)
            ?: throw UserProblem("Файл не сохранён. Проверьте доступность и выбранное качество.")
        if (t.isAudio && completed != file) throw UserProblem("Загрузка исходной записи не завершена.")
        return Ready(file, name)
    }

    private data class Audio(val codec: String, val containers: List<String>, val streams: Int) {
        fun ready(task: Transfer) = streams == 1 && task.ext in containers && codec == task.audioCodec
    }

    private fun inspectAudio(file: Path, stop: Stop): Audio {
        var streams = 0
        var firstCodec: String? = null
        var containers = emptyList<String>()
        execute(listOf(tool("ffprobe"), "-v", "error", "-protocol_whitelist", "file",
            "-show_entries", "stream=codec_type,codec_name:format=format_name", "-of", "compact=p=0",
            file.fileName.toString()), file.parent, stop) { line ->
            if (line.startsWith("format_name=")) containers = line.substringAfter('=').split(',')
            if ("codec_type=" in line) {
                streams++
                if (firstCodec == null && "codec_type=audio" in line)
                    firstCodec = line.substringAfter("codec_name=", "").substringBefore('|')
            }
        }
        return Audio(firstCodec ?: throw UserProblem("У этой записи нет аудиодорожки."), containers, streams)
    }

    private fun audioFile(t: Transfer, file: Path, source: Audio, stop: Stop, report: (DownloadProgress) -> Unit): Path {
        if (source.ready(t) && file.fileName.toString().endsWith("." + t.ext)) return file
        val size = Files.size(file)
        report(DownloadProgress(size, size, finished = true, conversion = t.ext.uppercase()))
        val out = file.resolveSibling(t.convertedName)
        // Leave the native sample rate and channel layout intact when the encoder supports them.
        val codec = when {
            source.codec == t.audioCodec -> listOf("-c:a", "copy")
            t.isMp3 -> listOf("-c:a", "libmp3lame", "-b:a", "320k")
            else -> listOf("-c:a", "aac", "-b:a", "256k")
        }
        try {
            execute(listOf(tool("ffmpeg"), "-nostdin", "-v", "error", "-protocol_whitelist", "file",
                "-i", file.fileName.toString(), "-map", "0:a:0", "-map_metadata", "-1", "-map_chapters", "-1",
                "-vn", "-sn", "-dn") + codec + listOf("-threads", "1", "-n", t.convertedName), file.parent, stop) {}
            if (!inspectAudio(out, stop).ready(t)) throw UserProblem("Не удалось подготовить аудио " + t.ext.uppercase())
            stop.check()
            // The queue keeps the source in this private job folder until the output is published.
            return out
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(out) }
            throw e
        }
    }

    fun preview(file: Path, output: Path, stop: Stop) {
        stop.check()
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && file.toRealPath() == file)
        require(plainDirectory(output.parent))
        if (!Files.notExists(output, LinkOption.NOFOLLOW_LINKS)) throw FileAlreadyExistsException(output.toString())
        // Give FFmpeg only a fresh local name. A failed render must never remove an existing cover.
        val temp = Files.createTempDirectory(output.parent, ".preview-")
        val frame = temp.resolve("frame.jpg")
        try {
            execute(listOf(tool("ffmpeg"), "-nostdin", "-v", "error", "-protocol_whitelist", "file",
                "-i", file.toString(), "-frames:v", "1", "-vf", "scale=320:180:force_original_aspect_ratio=increase,crop=320:180",
                "-threads", "1", "-n", frame.fileName.toString()), temp, stop) {}
            stop.check()
            check(plainDirectory(temp) && Files.isRegularFile(frame, LinkOption.NOFOLLOW_LINKS) && Files.size(frame) > 0)
            Files.move(frame, output)
        } finally {
            if (plainDirectory(temp)) {
                Files.deleteIfExists(frame)
                Files.deleteIfExists(temp)
            }
        }
    }
}

private val reservedFile = Regex("(?i)^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?$")
internal fun publish(t: Transfer, ready: Ready): Path {
    val dir = workFolder(t)
    val from = ready.file
    require(from.parent == dir && dir.toRealPath() == dir && Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS))
    val ext = from.fileName.toString().substringAfterLast('.')
    require(t.accepts(ext))
    val stem = cleanName(ready.title).let { if (reservedFile.matches(it)) "_$it" else it }
    for (n in 0..10000) {
        val suffix = if (n == 0) "" else " ($n)"
        val dest = dir.parent.resolve("$stem$suffix.$ext")
        try { return Files.move(from, dest) } catch (_: FileAlreadyExistsException) { continue }
    }
    throw UserProblem("Слишком много одноимённых файлов в папке.")
}
