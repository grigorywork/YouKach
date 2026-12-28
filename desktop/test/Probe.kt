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
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import org.json.JSONObject

private val video = "https://www.youtube.com/watch?v=abcdefghijk"
private val playlist = "https://www.youtube.com/playlist?list=PLabcdefghij"
private lateinit var dir: Path
private lateinit var out: Path

private class TestTools(bin: Path) : Tools(bin) {
    @Volatile var barrier: java.util.concurrent.CountDownLatch? = null
    override fun source(url: String): List<String> {
        barrier?.let { check(it.await(60,TimeUnit.SECONDS)) }
        val json = when {
            Links.collection(url) -> "list.json"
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

private fun ui(tools: TestTools) {
    Platform.startup {}
    Platform.setImplicitExit(false)
    val db = Library(dir.resolve("ui").also(Files::createDirectories))
    val target = Files.createDirectories(dir.resolve("YouKach"))
    db.preference("folder",target.toString())
    db.preference("compact","true")
    val stage = fx { StageFX() }
    val screen = fx { WindowView(stage,db,tools).apply { open() } }
    fun hit(id: String) = fx { (stage.scene.lookup("#$id") as Button).fire() }
    fun present(id: String) = fx { stage.scene.lookup("#$id") != null }
    fun layout() = stage.scene.lookup("#downloadLayout") as ComboBox<*>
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
        choose("Список")
        capture(stage,"settings")
        hit("back")
        fx { (stage.scene.lookup("#link") as TextField).text = playlist }
        hit("inspect")
        waitFor("playlist") { present("downloadAll") }
        Thread.sleep(1200)
        capture(stage,"playlist")
        hit("downloadAll")
        waitFor("downloadAll") { Files.list(target).use { it.filter { p -> p.toString().endsWith(".mp4") }.count() == 4L } }
        hit("downloads")
        capture(stage,"multiple")
        waitFor("playlist in list mode") {
            fx { stage.scene.root.lookupAll(".download-line").size == 4 && stage.scene.lookup(".cover") == null }
        }
    } finally {
        fx { screen.close();stage.close() }
    }
    // Reopen the same library to verify the persistent mode and a resumed large transfer.
    val reopened = Library(dir.resolve("ui"))
    val long = "Путешествие по Камчатке · Осенняя экспедиция · 8K · ".repeat(20)
    val held = Transfer(Links.WATCH + "abcdefghijl",long,"auto",4320,"mp4",10_000_000_000L,folder=target.toString())
    check(reopened.enqueue(held))
    reopened.pause(held.id,4_500_000_000L,held.bytes)
    val restored = fx { WindowView(stage,reopened,tools).apply { open() } }
    try {
        fx { stage.width = stage.minWidth }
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
            count=db.endOfCatalog()
        }
        check(db.catalogSize()==n && db.enqueueAll(dest,4320)==0)
        check(db.shelf(0).active == n)
        val last=db.catalog(n/PAGE_SIZE)
        check(last.rows.last().title == "Тест ${n-1}")
        interrupted = checkNotNull(db.claim())
        check(interrupted.title == "Тест 0")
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
    val preview = folder.resolve("cover.jpg")
    tools.preview(dest, preview,Stop())
    check(ImageIO.read(preview.toFile()).width==320)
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
    }
    val canceled = Stop().apply { cancel() }
    check(runCatching { tools.download(task,canceled) {} }.exceptionOrNull() is InterruptedException)
}

fun main(args: Array<String>) {
    dir = Path.of(args[0]).toRealPath()
    out = Path.of(args[1]).toAbsolutePath()
    val tools = TestTools(Path.of("bin").toAbsolutePath())
    val report = JSONObject().put("system",System.getProperty("os.name"))
    for (name in listOf("SSL_CERT_FILE", "SSL_CERT_DIR")) {
        val custom = mutableMapOf(name to "custom")
        configureDownloadTrust(custom)
        check(custom == mapOf(name to "custom"))
    }
    val env = mutableMapOf<String,String>()
    configureDownloadTrust(env)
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
    println("Queue and library PASS")
    engine(tools)
    report.put("download",true).put("preview",true).put("cleanup",true)
    println("Media PASS")
    if (args[3] == "ui") {
        try { ui(tools) } finally { Platform.exit() }
        report.put("ui",true).put("pause_ui",true).put("list_ui",true)
        println("GUI PASS")
    }
    Files.writeString(out.resolve("checks.json"), report.toString(2) + "\n")
}
