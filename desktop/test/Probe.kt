package ru.youkach.app

import javafx.application.Platform
import javafx.scene.control.Button
import javafx.scene.control.CheckBox
import javafx.scene.control.ComboBox
import javafx.scene.control.Label
import javafx.scene.control.ProgressBar
import javafx.scene.control.TextField
import javafx.scene.input.Clipboard
import javafx.scene.input.ClipboardContent
import javafx.scene.image.PixelFormat
import java.awt.image.BufferedImage
import java.nio.file.*
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import org.json.JSONArray
import org.json.JSONObject

private val video = "https://www.youtube.com/watch?v=abcdefghijk"
private val playlist = "https://www.youtube.com/playlist?list=PLabcdefghij"
private const val deniedPlaylist = VkLinks.PLAYLIST + "-900_45"
private const val DENIED = "Доступ к этой подборке ограничен владельцем."
private lateinit var dir: Path
private lateinit var out: Path

private class TestTools(bin: Path) : Tools(bin) {
    @Volatile var barrier: java.util.concurrent.CountDownLatch? = null
    @Volatile var listing = "list.json"
    val sources = java.util.concurrent.atomic.AtomicInteger()
    override fun source(url: String): List<String> {
        sources.incrementAndGet()
        barrier?.let { check(it.await(60,TimeUnit.SECONDS)) }
        val json = when {
            url == deniedPlaylist -> throw UserProblem(DENIED)
            Links.collection(url) -> listing
            url.startsWith(Links.WATCH + "qa") -> url.takeLast(1) + ".json"
            else -> "clip.json"
        }
        return listOf("--no-clean-info-json", "--load-info-json",dir.resolve(json).toString())
    }
}

private fun <T> fx(block: () -> T): T {
    val result = FutureTask(block)
    Platform.runLater(result)
    return result.get(15,TimeUnit.SECONDS)
}
internal fun <T> Queue.serialTest(task: Queue.() -> T): T {
    val result = CompletableFuture<T>()
    action { try { result.complete(task()) } catch (e: Throwable) { result.completeExceptionally(e) } }
    return result.get(15,TimeUnit.SECONDS)
}
private fun waitFor(label: String, valid: () -> Boolean) {
    repeat(480) { if (valid()) return; Thread.sleep(100) }
    error("Timed out at $label")
}
private fun capture(stage: StageFX, name: String) {
    Thread.sleep(360)
    fx {
        val image = stage.scene.snapshot(null)
        val w = image.width.toInt()
        val h = image.height.toInt()
        val pixels = IntArray(w*h)
        image.pixelReader.getPixels(0,0,w,h,PixelFormat.getIntArgbInstance(),pixels,0,w)
        val png = BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB)
        png.setRGB(0,0,w,h,pixels,0,w)
        ImageIO.write(png,"png",out.resolve("$name.png").toFile())
    }
}

private fun ui(tools: TestTools, audio: Boolean) {
    Platform.startup {}
    Platform.setImplicitExit(false)
    val db = Library(dir.resolve("ui").also(Files::createDirectories))
    val target = Files.createDirectories(dir.resolve("YouKach"))
    val music = target.resolve("Аудио")
    db.preference("folder",target.toString())
    db.preference("compact","true")
    db.preference("parallel","false")
    val stage = fx { StageFX() }
    val screen = fx { WindowView(stage,db,tools).apply { open() } }
    fun hit(id: String) = fx { (stage.scene.lookup("#$id") as Button).fire() }
    fun present(id: String) = fx { stage.scene.lookup("#$id") != null }
    fun layout() = stage.scene.lookup("#downloadLayout") as ComboBox<*>
    fun format() = stage.scene.lookup("#quality") as ComboBox<*>
    fun changeParallel(enabled: Boolean) = fx {
        val toggle = stage.scene.lookup("#parallel") as CheckBox
        check(toggle.isSelected != enabled)
        toggle.fire()
        check(toggle.isSelected == enabled)
    }
    fun inspect(link: String) {
        fx { (stage.scene.lookup("#link") as TextField).text = link }
        hit("inspect")
    }
    fun choose(mode: String) = fx {
        val picker = layout()
        val index = picker.items.indexOfFirst { it == mode }
        check(index >= 0)
        picker.selectionModel.select(index)
        check(layout().value == mode)
    }
    try {
        capture(stage,"home")
        fx {
            check(Clipboard.getSystemClipboard().setContent(ClipboardContent().apply { putString(video) }))
        }
        hit("paste")
        check(fx { (stage.scene.lookup("#link") as TextField).text == video })
        hit("inspect")
        waitFor("inspect") { present("download") }
        capture(stage,"quality")
        fun action(name: String) {
            waitFor(name) {
                fx {
                    val button = stage.scene.root.lookupAll(".button").filterIsInstance<Button>()
                        .firstOrNull { it.accessibleText == name } ?: return@fx false
                    button.fire()
                    true
                }
            }
        }
        val barrier = java.util.concurrent.CountDownLatch(1)
        tools.barrier = barrier
        try {
            hit("download")
            action("Пауза")
            waitFor("paused") { fx { stage.scene.root.lookupAll(".button").any { it.accessibleText == "Продолжить" } } }
            hit("downloads")
            capture(stage,"paused")
            check(fx { layout().value == "Компактно" })
            choose("Список")
            waitFor("thin paused row") {
                fx { stage.scene.lookup(".download-line .progress-bar") != null &&
                    stage.scene.root.lookupAll(".button").filterIsInstance<Button>().any { it.text == "Продолжить" } }
            }
            action("Продолжить")
            action("Пауза")
            action("Продолжить")
            hit("back")
        } finally {
            tools.barrier = null
            barrier.countDown()
        }
        waitFor("download") { Files.list(target).use { it.anyMatch { p -> p.toString().endsWith(".mp4") } } }
        hit("downloads")
        Thread.sleep(1100)
        check(fx { layout().value == "Список" })
        fx { (stage.scene.lookup(".download-line .check-box") as CheckBox).fire() }
        choose("Карточки")
        check(fx { stage.scene.lookup(".cover") != null && (stage.scene.lookup(".card .check-box") as CheckBox).isSelected })
        action("Снять выделение")
        capture(stage,"history")
        repeat(5) { hit("back");hit("downloads") }
        hit("back")
        check(fx { (stage.scene.lookup("#link") as TextField).text == video })
        hit("settings")
        changeParallel(true)
        choose("Список")
        capture(stage,"settings")
        hit("back")
        fun failedList(url: String, rows: Int): String {
            waitFor("playlist error") { present("lookupError") }
            return fx {
                val reason = stage.scene.lookup("#lookupError") as Label
                val field = stage.scene.lookup("#link") as TextField
                check(reason.isVisible && reason.text.isNotBlank())
                check(field.text == url && field.isEditable && !field.isDisabled)
                check(!stage.scene.lookup("#inspect").isDisabled)
                check(stage.scene.lookup("#download") == null)
                check((stage.scene.lookup("#downloadAll") != null) == (rows > 0))
                check(reason.parent.lookupAll(".check-box").size == rows)
                check(reason.parent.lookupAll(".button").filterIsInstance<Button>().none { it.text == "Повторить" })
                reason.text
            }
        }
        val list = JSONObject(Files.readString(dir.resolve("list.json")))
        val first = list.getJSONArray("entries").get(0)
        // The extractor prints the first valid row and then fails on the next entry.
        val partial = JSONArray().put(first).put(JSONObject().put("_type", "unavailable"))
        Files.writeString(dir.resolve("partial.json"), list.put("entries", partial).toString())
        Files.writeString(dir.resolve("empty.json"), list.put("entries", JSONArray()).toString())
        tools.listing = "partial.json"
        inspect(playlist)
        failedList(playlist, 1)
        fx { (stage.scene.lookup("#lookupError").parent.lookup(".check-box") as CheckBox).fire() }
        tools.listing = "empty.json"
        hit("inspect")
        failedList(playlist, 0)
        tools.listing = "list.json"
        inspect(deniedPlaylist)
        check(failedList(deniedPlaylist, 0) == DENIED)
        fx {
            val field = stage.scene.lookup("#link") as TextField
            field.text = playlist
            field.fireEvent(javafx.event.ActionEvent())
        }
        waitFor("playlist") { present("downloadAll") }
        check(!present("lookupError"))
        check(fx { stage.scene.root.lookupAll(".check-box").filterIsInstance<CheckBox>().none { it.isSelected } })
        Thread.sleep(1200)
        capture(stage,"playlist")
        hit("downloadAll")
        waitFor("downloadAll") { Files.list(target).use { it.filter { p -> p.toString().endsWith(".mp4") }.count() == 4L } }
        hit("downloads")
        capture(stage,"multiple")
        waitFor("playlist in list mode") {
            fx { stage.scene.root.lookupAll(".download-line").size == 4 && stage.scene.lookup(".cover") == null }
        }
        fun filter(id: String, n: Int, expectAudio: Boolean? = null) {
            hit(id)
            waitFor(id) {
                fx {
                    val lines = stage.scene.root.lookupAll(".download-line")
                    lines.size == n && "pill" in stage.scene.lookup("#$id").styleClass &&
                        lines.all {
                            val text = (it.lookup(".small") as Label).text
                            (expectAudio == null || ("M4A" in text || "MP3" in text) == expectAudio) &&
                                (it.lookup(".check-box") as? CheckBox)?.isSelected == false
                        }
                }
            }
        }
        fx { (stage.scene.lookup(".download-line .check-box") as CheckBox).fire() }
        filter("filterAudio",0)
        filter("filterVideo",4,false)
        filter("filterAll",4)
        hit("back")
        waitFor("playlist restored") { present("downloadAll") }
        fun audioPicker(type: String) = fx {
            val index = format().items.indexOfFirst { it == "Аудио $type" }
            check(index>=0)
            format().selectionModel.select(index)
            check((stage.scene.lookup("#folder") as Button).tooltip.text==music.toString())
        }
        fun audioFiles(ext: String, n: Int) = waitFor("$n $ext") {
            Files.isDirectory(music) && Files.list(music).use { it.filter { p -> p.toString().endsWith(".$ext") }.count()==n.toLong() }
        }
        if (audio) {
            audioPicker("M4A")
            fx {
                check((stage.scene.lookup("#downloadAll") as Button).text=="Скачать всё аудио")
            }
            hit("downloadAll")
            audioFiles("m4a",3)
            audioPicker("MP3")
            hit("downloadAll")
            audioFiles("mp3",3)
            hit("downloads")
            waitFor("mixed history") { fx { stage.scene.root.lookupAll(".download-line").size == 10 } }
            filter("filterAudio",6,true)
            capture(stage,"audioDownloads")
            action("Скопировать файл для отправки")
            waitFor("copy audio") { fx { Clipboard.getSystemClipboard().files.singleOrNull()?.extension=="mp3" } }
            fx { (stage.scene.lookup(".download-line .check-box") as CheckBox).fire() }
            filter("filterVideo",4,false)
            filter("filterAll",10)
            hit("back")
        }
        val sources = tools.sources.get()
        inspect("https://music.yandex.ru/album/1/track/1?from=share")
        waitFor("official handoff only") { present("openMusic") }
        check(!present("download") && !present("downloadAll") && !present("noAudio"))
        check(tools.sources.get()==sources)
        if (audio) {
            inspect(video)
            waitFor("no sound warning") { present("noAudio") }
            check(!present("download"))
            inspect(Links.WATCH+"qa000000004")
            waitFor("single audio") { present("download") }
            check(fx { (stage.scene.lookup("#download") as Button).text=="Скачать аудио" })
            audioPicker("M4A")
            hit("download")
            audioFiles("m4a",4)
            audioPicker("MP3")
            capture(stage,"audio")
            hit("download")
            audioFiles("mp3",4)
        }
    } finally {
        fx { screen.close();stage.close() }
    }
    // Reopen the same library to verify the persistent mode and a resumed large transfer.
    val reopened = Library(dir.resolve("ui"))
    check(reopened.preference("parallel") == "2" && reopened.parallelLimit() == 2)
    val long = "Путешествие по Камчатке · Осенняя экспедиция · 8K · ".repeat(20)
    val held = Transfer(Links.WATCH + "abcdefghijl",long,"auto",4320,"mp4",10_000_000_000L,folder=target.toString())
    check(reopened.enqueue(held))
    reopened.pause(held.id,4_500_000_000L,held.bytes)
    val restored = fx { WindowView(stage,reopened,tools).apply { open() } }
    try {
        fx { stage.width = stage.minWidth }
        if (audio) check(fx { format().value=="Аудио MP3" })
        hit("settings")
        changeParallel(false)
        hit("back")
        hit("downloads")
        waitFor("saved list mode") { fx { stage.scene.lookup(".download-line .progress-bar") != null } }
        capture(stage,"list")
        fx {
            val line = checkNotNull(stage.scene.lookup(".download-line"))
            val sub = line.lookup(".small") as Label
            val title = line.lookup(".value") as Label
            val bar = line.lookup(".progress-bar") as ProgressBar
            check(layout().value == "Список" && title.tooltip.text == long)
            check(line.layoutBounds.height <= 52 && title.width > 0 && sub.width >= 250 && sub.text.contains("На паузе"))
            check(bar.progress == 0.45 && bar.height in 1.0..4.0)
            val resume = line.lookupAll(".button").filterIsInstance<Button>().first { it.text == "Продолжить" }
            check(resume.localToScene(resume.boundsInLocal).maxX <= stage.scene.width)
        }
    } finally {
        fx { restored.close();stage.close() }
    }
    Library(dir.resolve("ui")).use {
        check(it.preference("parallel") == "1" && it.parallelLimit() == 1)
    }
}

private fun mediaLibrary() {
    val path = Files.createDirectories(dir.resolve("old-library"))
    val dest = path.toString()
    val sub = path.resolve("Аудио")
    Files.writeString(sub, "preserve")
    check(runCatching { prepareDirectory(dest,true) }.exceptionOrNull() is UserProblem && Files.readString(sub)=="preserve")
    Files.delete(sub)
    if (!windows) {
        Files.createSymbolicLink(sub,dir)
        check(runCatching { prepareDirectory(dest,true) }.exceptionOrNull() is UserProblem)
        Files.delete(sub)
    }
    check(Path.of(prepareDirectory(dest,true))==sub && prepareDirectory(dest)==dest)
    val first = Entry(video, "Ролик",2)
    val old = first.task(1080,dest)
    Library(path).use { db ->
        check(db.enqueue(old))
        db.pause(old.id,70,100)
    }
    // Simulate the former reservation index on the URL alone.
    java.sql.DriverManager.getConnection("jdbc:sqlite:" + path.resolve("library.db")).use { conn ->
        conn.createStatement().use { sql ->
            sql.execute("DROP INDEX reserved_formats")
            sql.execute("ALTER TABLE jobs DROP COLUMN audioProof")
            sql.execute("ALTER TABLE jobs DROP COLUMN fileIdentity")
            sql.execute("CREATE UNIQUE INDEX reserved ON jobs(url) WHERE stage IN ('WAIT','FETCHING','PAUSED')")
        }
    }
    val n = PAGE_SIZE + 9
    val audio = first.task(AUDIO_LIMIT,dest)
    Library(path).use { db ->
        check(db.lookup(old.id)?.task?.partialBytes==70L && db.audioProof(old.id)==null)
        check(db.enqueue(audio) && !db.enqueue(first.task(AUDIO_LIMIT,dest)) && !db.enqueue(first.task(360,dest)))
        db.append((0 until n).map { Entry(Links.WATCH + "qa" + (200_000_000 + it), "Парный $it",13) })
        check(db.enqueueAll(dest,720)==n && db.enqueueAll(dest,AUDIO_LIMIT)==n && db.enqueueAll(dest,AUDIO_LIMIT)==0)
        val tracks = db.shelf(1,MediaFilter.AUDIO)
        check(tracks.active==n+1 && tracks.history.count==n+1 && tracks.history.rows.size==10)
        check(tracks.history.rows.all { it.task.isAudio && it.task.selector==AUDIO_SELECTOR && it.task.quality==0 })
        val mp3 = first.task(AUDIO_MP3_LIMIT,dest)
        check(db.enqueue(mp3) && !db.enqueue(first.task(AUDIO_MP3_LIMIT,dest)))
        check(db.enqueueAll(dest,AUDIO_MP3_LIMIT)==n && db.enqueueAll(dest,AUDIO_MP3_LIMIT)==0)
        val both = 2*(n+1)
        check(db.shelf(2,MediaFilter.AUDIO).history.rows.all { it.task.isMp3 && it.task.selector==AUDIO_MP3_SELECTOR })
        check(db.pauseWaiting(MediaFilter.AUDIO)==both && db.shelf(0).active==n)
        check(db.resume(null,MediaFilter.VIDEO)==1 && db.shelf(0).paused==both)
        check(db.resume(null,MediaFilter.AUDIO)==both)
        val audioWork = Files.createDirectory(workFolder(audio))
        val input = Files.writeString(audioWork.resolve("clip.m4a"),"ready")
        db.saveAudio(audio,audio.title,AudioInput(input).proof(audio,Stop()))
        db.cancelAll(filter=MediaFilter.AUDIO)
        check(!Files.exists(audioWork) && db.audioProof(audio.id)==null)
        check(db.shelf(0,MediaFilter.AUDIO).active==0 && db.shelf(0,MediaFilter.VIDEO).active==n+1)
        check(db.shelf(1,MediaFilter.VIDEO).history.rows.none { it.task.isAudio })
        check(db.forget(setOf(audio.id),false)==0 && db.lookup(old.id)?.task?.active==true)
        check(db.shelf(0).history.count==3*n+2)
    }
}

private fun mixedQueue(tools: TestTools) {
    val home = Files.createDirectories(dir.resolve("mixed-queue"))
    val clip = Entry(video,"Общий адрес",2)
    val movie = clip.task(720,home.toString())
    val audio = clip.task(AUDIO_MP3_LIMIT,prepareDirectory(home.toString(),true))
    val barrier = java.util.concurrent.CountDownLatch(1)
    tools.barrier = barrier
    try {
        val db = Library(home)
        check(db.parallelLimit() == 2)
        db.preference("parallel","false")
        Queue(db,tools,{},{}).use { queue ->
            queue.serialTest {
                fun stage(t: Transfer) = checkNotNull(library.lookup(t.id)).task.stage
                check(library.enqueue(movie) && library.enqueue(audio))
                pump()
                check(stage(movie)==Stage.FETCHING && stage(audio)==Stage.WAIT)
                setParallel(2)
                check(stage(movie)==Stage.FETCHING && stage(audio)==Stage.FETCHING)
                pauseAll(MediaFilter.AUDIO)
                check(stage(audio)==Stage.PAUSED && stage(movie)==Stage.FETCHING)
                resume(filter=MediaFilter.AUDIO)
                pauseAll(MediaFilter.VIDEO)
                check(stage(audio)==Stage.WAIT && stage(movie)==Stage.PAUSED)
                cancelAll(MediaFilter.AUDIO)
                check(stage(audio)==Stage.CANCELED && stage(movie)==Stage.PAUSED)
            }
        }
    } finally {
        tools.barrier = null
        barrier.countDown()
    }
}

private fun audioEngine(tools: TestTools) {
    val folder = Files.createDirectories(dir.resolve("audio")).toRealPath()
    fun fixture(n: Int, limit: Int = AUDIO_LIMIT) =
        Entry(Links.WATCH + "qa00000000$n","Образец $n",2).task(limit,folder.toString())
    for (n in listOf(4,1,5)) {
        val task = fixture(n)
        val info = tools.inspect(task.url,dir,Stop())
        check(info.preferred(AUDIO_LIMIT).isAudio && info.audio?.ext=="m4a")
        check(info.preferred(AUDIO_MP3_LIMIT).ext=="mp3")
        check(info.options.isEmpty()==(n==5))
        check(info.preferred(720).isAudio==(n==5))
        val records = mutableListOf<DownloadProgress>()
        val result = tools.download(task, Stop()) { records.add(it) }
        check(records.any { it.downloaded>0 })
        val saved = publish(task,result)
        check(saved.fileName.toString().endsWith(".m4a"))
        if (n==4) check(Files.mismatch(saved, dir.resolve("tone.m4a")) == -1L)
        else check(records.last().conversion=="M4A")
        Library(folder).use { db ->
            check(db.enqueue(task))
            db.complete(checkNotNull(db.claim()),saved,info.title)
            val item = checkNotNull(db.lookup(task.id))
            check(verifiedFile(item)==saved)
            check(runCatching { verifiedFile(item.copy(task=item.task.copy(ext="mp4"))) }.isFailure)
            check(db.forget(setOf(task.id),false)==0 && Files.exists(saved))
        }
        clearParts(task)
    }
    for (n in listOf(4,1,5,7,8,9)) {
        val mp3 = fixture(n,AUDIO_MP3_LIMIT)
        val work = workFolder(mp3)
        val output = work.resolve("clip.audio.mp3")
        val records = mutableListOf<DownloadProgress>()
        val converted = tools.download(mp3,Stop()) { records.add(it) }
        if (n==7) {
            check(records.none { it.conversion.isNotEmpty() })
            check(Files.mismatch(publish(mp3,converted),dir.resolve("tone.mp3")) == -1L)
            clearParts(mp3)
            continue
        }
        val status = records.last()
        check(status.conversion=="MP3" && status.percent<0 && "Аудио MP3" in status.label)
        check(converted.file==output)
        val original = Files.list(work).use { files ->
            files.filter { it.fileName.toString() in setOf("clip.m4a","clip.webm","clip.mp4") }.toList().single()
        }
        if (n!=1 && n!=8) check(!original.toString().endsWith(".mp4"))
        val savedMp3 = publish(mp3,converted)
        check(Files.exists(original) && savedMp3.fileName.toString().endsWith(".mp3"))
        clearParts(mp3)
        check(!Files.exists(work) && Files.size(savedMp3)>1000)
    }
    for (silent in listOf(fixture(6),fixture(6).copy(url=video))) {
        val failure = runCatching { tools.download(silent,Stop()) {} }.exceptionOrNull()
        check(failure is UserProblem && "аудиодорожк" in failure.message.orEmpty()) { "Silent source: $failure" }
        clearParts(silent)
    }
}

private fun database(n: Int): JSONObject {
    val path = Files.createDirectories(dir.resolve("database"))
    val dest = Files.createDirectories(dir.resolve("queue")).toRealPath().toString()
    val started = System.nanoTime()
    val interrupted: Transfer
    Library(path).use { db ->
        var count = 0
        for (start in 0 until n step 512) {
            val rows = (start until minOf(start+512,n)).map {
                Entry(Links.WATCH + "qa" + (100_000_000 + it), "Тест $it",13)
            }
            db.append(rows + rows.take(17))
            check(db.enqueueAll(dest,4320,count) == rows.size)
            count=db.catalogSize()
        }
        check(db.catalogSize()==n && db.enqueueAll(dest,4320)==0)
        val middle = db.catalog(n / PAGE_SIZE / 2)
        check(middle.rows.map { it.title } == middle.rows.indices.map { "Тест ${middle.index*PAGE_SIZE+it}" })
        check(db.shelf(0).active == n)
        val last=db.catalog(n/PAGE_SIZE)
        check(last.rows.last().title == "Тест ${n-1}")
        interrupted = checkNotNull(db.claim())
        check(interrupted.title == "Тест 0")
        check(workFolder(interrupted).parent.toString()==dest)
        db.clearCatalog()
        val repeated = Entry(Links.WATCH+"abcdefghijk","Новый список",4)
        db.append(listOf(repeated, repeated))
        check(db.catalogSize()==1 && db.catalog(1).rows.single()==repeated)
    }
    Library(path).use { db ->
        check(db.lookup(interrupted.id)?.task?.stage == Stage.FAILED)
        check(db.pauseWaiting() == n-1)
        check(db.shelf(0).paused == n-1 && db.claim()==null)
        val paused = db.shelf(0).history.rows.first().task
        check(paused.stage == Stage.PAUSED)
        check(db.forget(setOf(paused.id), false) == 0 && db.lookup(paused.id) != null)
        check(db.resume(null) == n-1)
        check(db.retry(interrupted.id))
        check(db.claim()?.id == interrupted.id)
        db.cancel(interrupted.id)
        check(db.claim()?.title == "Тест 1")
        fun held(suffix: Char): Pair<Transfer, Path> {
            val t = Transfer(Links.WATCH + "abcdefghij" + suffix, "Пауза", "auto", 720, "mp4", 100, folder = dest)
            check(db.enqueue(t))
            val part = Files.createDirectory(workFolder(t)).resolve("clip.mp4.part")
            Files.write(part, byteArrayOf(1,2,3))
            db.pause(t.id, 3, 100)
            return t to part
        }
        val (queued, idle) = held('u')
        val (saved, pausedPart) = held('v')
        val (working, busyPart) = held('w')
        val keep = Files.writeString(idle.resolveSibling("keep.txt"), "preserve")
        check(db.resume(queued.id) == 1 && db.resume(working.id) == 1)
        db.cancelAll(setOf(working.id))
        val cancelled = checkNotNull(db.lookup(queued.id)).task
        check(cancelled.stage == Stage.CANCELED && cancelled.partialBytes == 0L)
        check(!Files.exists(idle) && Files.readString(keep) == "preserve")
        check(Files.size(busyPart) == 3L && db.lookup(working.id)?.task?.stage == Stage.CANCELED)
        check(Files.size(pausedPart) == 3L && db.lookup(saved.id)?.task?.stage == Stage.PAUSED)
        check(db.shelf(0).active == 0)
    }
    return JSONObject().put("rows",n).put("order",true).put("duplicates",0)
        .put("cancel_cleanup",true).put("recovered",true).put("elapsed_ms",(System.nanoTime()-started)/1_000_000)
}

private fun privateStorage(tools: TestTools, task: Transfer, source: Path) {
    val home = Files.createDirectory(dir.resolve("private-home"))
    check(dataDirectory(home, true, "relative") == home.resolve("AppData/Local/YouKach"))
    check(dataDirectory(home, false, "") == home.resolve(".local/share/YouKach"))
    val parent = Files.createDirectory(home.resolve("configured"))
    val shared = PosixFilePermissions.fromString("rwxr-xr-x")
    if (!windows) Files.setPosixFilePermissions(parent, shared)
    val data = dataDirectory(home, true, parent.toString())
    check(data == parent.resolve("YouKach"))
    val directory = Files.createDirectory(data.resolve("covers"))
    if (!windows) Files.setPosixFilePermissions(directory, shared)
    val cache = CoverCache(data)
    val preview = checkNotNull(cache.path(task.id))
    val keep = Files.writeString(data.resolve(task.id + ".jpg"), "preserve")
    check(cache.path("../" + task.id) == null)
    cache.remove("../" + task.id)
    check(Files.readString(keep) == "preserve")
    tools.preview(source, preview, Stop())
    check(cache.existing(task.id) == preview && ImageIO.read(preview.toFile()).width == 320)
    val original = Files.readAllBytes(preview)
    check(runCatching { tools.preview(source, preview, Stop()) }.exceptionOrNull() is FileAlreadyExistsException)
    check(original.contentEquals(Files.readAllBytes(preview)))
    cache.remove(task.id)
    check(!Files.exists(preview))
    val empty = Files.createFile(home.resolve("empty.mp4"))
    check(runCatching { tools.preview(empty, preview, Stop()) }.isFailure)
    check(Files.list(directory).use { it.findAny().isEmpty })
    if (!windows) {
        val privateMode = PosixFilePermissions.fromString("rwx------")
        for (path in listOf(data, directory, workFolder(task))) check(Files.getPosixFilePermissions(path) == privateMode)
        check(Files.getPosixFilePermissions(parent) == shared)
        Files.createSymbolicLink(preview, keep)
        check(cache.existing(task.id) == null)
        check(runCatching { tools.preview(source, preview, Stop()) }.isFailure)
        cache.remove(task.id)
        check(Files.isSymbolicLink(preview) && Files.readString(keep) == "preserve")
        Files.delete(preview)
        Files.delete(directory)
        Files.createSymbolicLink(directory, data)
        check(cache.path(task.id) == null && CoverCache(data).path(task.id) == null)
        cache.remove(task.id)
        check(Files.readString(keep) == "preserve")
        Files.delete(directory)
        Files.createSymbolicLink(directory, parent)
        check(runCatching { privateDirectory(directory) }.isFailure && Files.getPosixFilePermissions(parent) == shared)
        Files.delete(directory)
    }
}

private fun engine(tools: TestTools) {
    val folder = Files.createDirectories(dir.resolve("файлы и пробелы")).toRealPath()
    val info = tools.inspect(video,dir,Stop())
    check(info.options.isNotEmpty())
    val rows = mutableListOf<Entry>()
    tools.catalog(playlist, dir, Stop()) { _, items -> rows.addAll(items) }
    check(rows.map { it.url }.distinct().size==3)
    val sample = IllegalStateException("Sample complete")
    val early = Stop()
    var callbacks = 0
    val error = runCatching {
        tools.catalog(playlist, dir, early) { _, entries ->
            check(entries.isNotEmpty())
            callbacks++
            early.cancel()
            throw sample
        }
    }.exceptionOrNull()
    check(callbacks == 1 && error === sample)
    val task = Transfer(video,"Fixture","auto",0,"mp4",0L,folder=folder.toString())
    val records = mutableListOf<DownloadProgress>()
    val ready = tools.download(task, Stop()) { records.add(it) }
    check(records.any { it.downloaded>0 })
    val sentinel = folder.resolve("Пример.mp4")
    Files.writeString(sentinel,"old")
    val dest = publish(task, ready.copy(title="Пример"))
    check(Files.readString(sentinel)=="old" && dest.fileName.toString()=="Пример (1).mp4")
    check(Files.mismatch(dest,dir.resolve("seed.mp4")) == -1L)
    privateStorage(tools,task,dest)
    Library(dir).use { db ->
        check(db.enqueue(task))
        check(!db.enqueue(task.copy(id=java.util.UUID.randomUUID().toString())))
        db.complete(checkNotNull(db.claim()),dest,"Пример")
        check(verifiedFile(db.lookup(task.id)!!) == dest)
        check(db.forget(setOf(task.id),false)==0 && Files.exists(dest))
        check(db.enqueue(task))
        db.complete(checkNotNull(db.claim()),dest,"Пример")
        Files.writeString(dest,"replacement")
        check(db.forget(setOf(task.id),true)==1 && Files.readString(dest)=="replacement")
        db.complete(task,dest,"Пример")
        check(db.forget(setOf(task.id),true)==0 && !Files.exists(dest))
        val shared = task.copy(url="https://disk.yandex.ru/d/fixture")
        check(db.enqueue(shared))
        Files.writeString(dest, "original")
        db.complete(checkNotNull(db.claim()),dest,"Пример")
        val retained = checkNotNull(db.lookup(task.id))
        check(retained.task.url == "https://disk.yandex.ru/" && retained.identity != null)
        val stamp = Files.getLastModifiedTime(dest)
        Files.move(dest, folder.resolve("moved.mp4"))
        Files.writeString(dest, "replaced")
        Files.setLastModifiedTime(dest, stamp)
        check(runCatching { verifiedFile(retained) }.isFailure)
        check(db.forget(setOf(task.id), true) == 1 && db.lookup(task.id) == retained)
        check(db.forget(setOf(task.id), false) == 0 && Files.readString(dest) == "replaced")
    }
    val canceled = Stop().apply { cancel() }
    check(runCatching { tools.download(task,canceled) {} }.exceptionOrNull() is InterruptedException)
}

fun main(args: Array<String>) {
    dir = Path.of(args[0]).toRealPath()
    out = Path.of(args[1]).toAbsolutePath()
    val tools = TestTools(Path.of("bin").toAbsolutePath())
    val audio = args.getOrNull(4) == "audio"
    val report = JSONObject().put("system",System.getProperty("os.name"))
    for (name in listOf("SSL_CERT_FILE", "SSL_CERT_DIR")) {
        val custom = mutableMapOf(name to "custom")
        configureDownloadTrust(custom)
        check(custom == mapOf(name to "custom"))
    }
    val env = mutableMapOf<String,String>()
    configureDownloadTrust(env)
    val fedora = "/etc/pki/java/cacerts"
    val extracted = "/etc/pki/ca-trust/extracted/java/cacerts"
    check(systemJavaTrustStore { it == fedora || it == extracted } == fedora)
    check(systemJavaTrustStore { it == extracted } == extracted)
    check(systemJavaTrustStore { false } == null)
    if (windows) check(env.isEmpty())
    else if (Files.isReadable(Path.of("/etc/ssl/certs/ca-certificates.crt"))) {
        check(env["SSL_CERT_FILE"] == "/etc/ssl/certs/ca-certificates.crt")
    }
    report.put("trust",true)
    val links = Files.readAllLines(dir.resolve("cases.tsv"))
    for ((i, row) in links.withIndex()) {
        val parts = row.split('\t')
        check(Links.extract(parts[3]) == parts[2]) { "Link case ${i+1}" }
    }
    for (url in listOf("file:///private", "https://youtube.com@127.0.0.1/watch?v=abcdefghijk",
        "https://localhost/watch?v=abcdefghijk","https://vkvideo.ru.example.org/video-1_2"))
        check(Links.extract(url)==null)
    report.put("links",links.size)
    report.put("database",database(args[2].toInt()))
    mediaLibrary()
    report.put("media_filters",true)
    println("Queue and library PASS")
    engine(tools)
    report.put("download",true).put("preview",true).put("cleanup",true).put("private_storage",true)
    println("Media PASS")
    if (audio) {
        mixedQueue(tools)
        audioEngine(tools)
        prepareOfflineAudio(tools,dir)
        report.put("m4a",true).put("mp3",true).put("mp3_copy",true).put("interrupted_mp3",true).put("mixed_queue",true)
            .put("aac_copy",true).put("opus_conversion",true).put("silent_rejected",true)
        println("Audio PASS")
    }
    if (args[3] == "ui") {
        try { ui(tools,audio) } finally { Platform.exit() }
        report.put("ui",true).put("pause_ui",true).put("list_ui",true).put("filters_ui",true).put("music_handoff",true)
        report.put("empty_list_ui",true).put("partial_list_ui",true).put("list_retry_ui",true)
        report.put("parallel_preference",true)
        if (audio) report.put("audio_ui",true).put("audio_playlist",true).put("copy_audio",true)
        println("GUI PASS")
    }
    Files.writeString(out.resolve("checks.json"), report.toString(2) + "\n")
}
