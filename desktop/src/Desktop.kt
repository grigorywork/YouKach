package ru.youkach.app

import javafx.animation.*
import javafx.application.Application
import javafx.application.Platform
import javafx.geometry.*
import javafx.scene.*
import javafx.scene.control.*
import javafx.scene.image.*
import javafx.scene.input.*
import javafx.scene.layout.*
import javafx.scene.paint.Color
import javafx.scene.shape.Circle
import javafx.scene.shape.Rectangle
import javafx.stage.DirectoryChooser
import javafx.util.Duration
import java.nio.channels.FileChannel
import java.nio.file.*
import java.nio.file.StandardOpenOption.*
import java.util.concurrent.atomic.AtomicBoolean

fun main(args: Array<String>) {
    useSystemNetwork()
    Application.launch(Desktop::class.java, *args)
}

internal fun dataDirectory(): Path {
    val home = Path.of(System.getProperty("user.home"))
    val parent = if (windows) System.getenv("LOCALAPPDATA")?.let(Path::of) ?: home.resolve("AppData/Local")
        else System.getenv("XDG_DATA_HOME")?.let(Path::of)?.takeIf { it.isAbsolute } ?: home.resolve(".local/share")
    return Files.createDirectories(parent.resolve("YouKach"))
}

class Desktop : Application() {
    private var lock: FileChannel? = null
    private var screen: WindowView? = null
    override fun start(stage: StageFX) {
        val home = dataDirectory()
        val handle = FileChannel.open(home.resolve("instance.lock"), CREATE, WRITE)
        lock = handle
        if (handle.tryLock() == null) {
            Alert(Alert.AlertType.INFORMATION, "YouKach уже работает. Вставьте ссылку в открытое окно.").showAndWait()
            Platform.exit()
            return
        }
        val lib = Library(home)
        screen = WindowView(stage, lib, Tools(Path.of("bin").toAbsolutePath())).also {
            it.open(parameters.raw.firstOrNull().orEmpty())
        }
    }
    override fun stop() { screen?.close(); lock?.close() }
}

internal typealias StageFX = javafx.stage.Stage
internal enum class View { HOME, DOWNLOADS, SETTINGS }
private enum class DownloadLayout(val label: String) {
    CARDS("Карточки"), COMPACT("Компактно"), LIST("Список");

    companion object {
        fun load(db: Library): DownloadLayout {
            val saved = db.preference("downloadLayout")
            return entries.find { it.name == saved }
                ?: if (db.preference("compact") == "true") COMPACT else CARDS
        }
    }
}
private val qualities = listOf(0,AUDIO_LIMIT,AUDIO_MP3_LIMIT,4320,2160,1440,1080,720,480,360)
private fun qualityName(value: Int) = when(value) {
    0 -> "Лучшее"
    AUDIO_LIMIT -> audioOption().label
    AUDIO_MP3_LIMIT -> audioOption(mp3=true).label
    4320 -> "8K · 4320p"
    2160 -> "4K · 2160p"
    else -> "${value}p"
}
private data class Snapshot(val shelf: Shelf, val catalog: Page<Entry>, val source: String, val heading: String,
                            val busy: Boolean, val following: Boolean, val video: Video?, val error: String)

internal class WindowView(private val stage: StageFX, private val db: Library, tools: Tools) {
    private val mark = Image(javaClass.getResourceAsStream("/icon.png"))
    private val root = StackPane()
    private val center = VBox(16.0).apply {
        maxWidth = 974.0
        padding = Insets(17.0,36.0,34.0,36.0)
    }
    private val frame = StackPane(center).apply { alignment=Pos.TOP_CENTER }
    private val scroll = ScrollPane(frame).apply {
        isFitToWidth = true
        hbarPolicy = ScrollPane.ScrollBarPolicy.NEVER
    }
    private val border = BorderPane(scroll)
    private val snack = label("", "toast").apply { isMouseTransparent = true; show(false) }
    private val hideSnack = PauseTransition(Duration.seconds(4.0)).apply { setOnFinished { snack.show(false) } }
    private val dirty = AtomicBoolean(true)
    private val loading = AtomicBoolean(false)
    private var current = View.HOME
    private var beforeSettings = View.HOME
    private var tableOffset = 0.0
    private var historyPage = 0
    private var historyFilter = MediaFilter.ALL
    private val visibleFilter get() = if (current == View.DOWNLOADS) historyFilter else MediaFilter.ALL
    private var catalogPage = 0
    private var lookupGeneration = 0L
    private var folder = db.preference("folder") ?: location(Path.of(System.getProperty("user.home"))).toString()
    private var quality = db.preference("quality")?.toIntOrNull()?.takeIf { it in qualities } ?: 0
    private var light = db.preference("light") == "true"
    private var motion = db.preference("motion") != "false"
    private var downloadLayout = DownloadLayout.load(db)
    private var choosingLayout = false
    private var parallel = db.preference("parallel") != "1"
    private val selected = mutableSetOf<String>()
    private val marked = linkedMapOf<String, Entry>()
    private val queue = Queue(db, tools, { dirty.set(true) }, ::message)
    private val input = TextField().apply {
        promptText = "Вставьте ссылку"
        id = "link"
        maxWidth = Double.MAX_VALUE
        textFormatter = TextFormatter<String> { change ->
            if (change.controlNewText.length <= Links.INPUT_LIMIT) change else null
        }
    }
    private val results = VBox(10.0)
    private val destination = button("", Sign.FOLDER) { chooseFolder() }.apply {
        minWidth=60.0
        maxWidth=194.0
        textOverrun=OverrunStyle.LEADING_ELLIPSIS
        id="folder"
    }
    private val downloads = button("Загрузки", Sign.DOWN, "pill") { navigate(View.DOWNLOADS) }.apply { id="downloads" }
    private var currentVideo: Video? = null
    private var option: Option? = null
    private val tick = Timeline(KeyFrame(Duration.millis(250.0), javafx.event.EventHandler {
        if (dirty.get() && loading.compareAndSet(false,true)) refresh()
        meters.values.forEach { it() }
    })).apply { cycleCount = Animation.INDEFINITE }
    private var last: Snapshot? = null
    private val meters = hashMapOf<String, () -> Unit>()
    private var animation: Animation? = null
    private var modal: Node? = null

    fun open(value: String = "") {
        stage.title = "YouKach"
        stage.icons.add(mark)
        root.children.addAll(border, snack)
        StackPane.setAlignment(snack, Pos.BOTTOM_CENTER)
        StackPane.setMargin(snack, Insets(0.0,20.0,24.0,20.0))
        val scene = Scene(root, 1024.0, 756.0)
        scene.stylesheets.add(javaClass.getResource("/youkach.css")!!.toExternalForm())
        stage.minWidth = 820.0
        stage.minHeight = 570.0
        stage.scene = scene
        scene.addEventFilter(KeyEvent.KEY_PRESSED) { event ->
            if (event.code == KeyCode.ESCAPE && modal != null) {
                dismiss(); event.consume()
            } else if (modal == null) when {
                event.code == KeyCode.ESCAPE && current != View.HOME -> { back();event.consume() }
                event.isShortcutDown && event.code == KeyCode.L -> {
                    navigate(View.HOME); input.requestFocus();input.selectAll();event.consume()
                }
                event.isShortcutDown && event.code == KeyCode.J -> { navigate(View.DOWNLOADS);event.consume() }
            }
        }
        scene.setOnDragOver { e ->
            if (modal == null && (e.dragboard.hasUrl() || e.dragboard.hasString())) e.acceptTransferModes(TransferMode.COPY)
            e.consume()
        }
        scene.setOnDragDropped { e ->
            val link = Links.firstPasted(sequenceOf(e.dragboard.url,e.dragboard.string))
            if (link != null && modal == null) { navigate(View.HOME);input.text = link.original; e.isDropCompleted = true }
            e.consume()
        }
        theme()
        Links.firstPasted(sequenceOf(value))?.let { input.text = it.original }
        input.setOnAction { checkInput() }
        layout()
        stage.show()
        queue.action { pump() }
        tick.play()
    }

    private fun theme() {
        root.styleClass.setAll(if (light) listOf("root","light") else listOf("root"))
    }
    private fun message(text: String) {
        Platform.runLater {
            snack.text = text
            snack.show(true)
            hideSnack.playFromStart()
        }
    }
    private fun preference(key: String, value: Any) = queue.action { library.preference(key,value.toString()) }
    private fun refresh() {
        dirty.set(false)
        val hp = if (current == View.DOWNLOADS) historyPage else 0
        val filter = visibleFilter
        val cp = catalogPage
        val generation = lookupGeneration
        queue.action {
            try {
                val data = Snapshot(library.shelf(hp, filter), library.catalog(cp), source, heading, inspecting, subscribed, video, problem)
                Platform.runLater {
                    if (filter != visibleFilter || generation != lookupGeneration) return@runLater
                    last = data
                    paint(data)
                }
            } finally { loading.set(false) }
        }
    }

    private fun back() = navigate(if (current == View.SETTINGS) beforeSettings else View.HOME)
    private fun navigate(next: View) {
        if (next == current) return
        val previous = current
        if (previous == View.DOWNLOADS) tableOffset = scroll.vvalue
        if (next == View.SETTINGS) beforeSettings = previous
        current = next
        layout()
        val position = if (current == View.DOWNLOADS) tableOffset else 0.0
        Platform.runLater { scroll.vvalue = position }
        animation?.stop()
        center.opacity=1.0; center.translateX=0.0
        if (motion) {
            val duration = Duration.millis(if (next.ordinal > previous.ordinal) 205.0 else 175.0)
            animation = ParallelTransition(
                FadeTransition(duration,center).apply { fromValue=0.65; toValue=1.0 },
                TranslateTransition(duration,center).apply {
                    fromX=if (next.ordinal > previous.ordinal) 24.0 else -24.0
                    toX=0.0
                    interpolator=Interpolator.EASE_OUT
                }
            ).apply { play() }
        }
    }

    private fun layout() {
        val logo = ImageView(mark).apply { fitWidth=39.0;fitHeight=39.0 }
        val brand = row(logo, label("YouKach","brand"), gap=11.0).apply {
            setOnMouseClicked { navigate(View.HOME) }
            cursor = Cursor.HAND
        }
        val settings = tool("Настройки", Sign.SETTINGS) { navigate(View.SETTINGS) }.apply { id = "settings" }
        val head = row(brand,space(),gap=17.0).styled("nav")
        if (current != View.HOME) head.children.add(button(if(current==View.SETTINGS && beforeSettings==View.DOWNLOADS) "К загрузкам" else "На главную",Sign.BACK) { back() }.apply { id="back" })
        if (current == View.HOME) head.children.add(downloads)
        if (current != View.SETTINGS) head.children.add(settings)
        border.top = head
        center.children.clear()
        results.children.clear()
        meters.clear()
        input.onKeyReleased = null
        if (current == View.HOME) {
            center.children.addAll(hero(), form(), results)
        } else if (current == View.SETTINGS) {
            center.children.addAll(label("Настройки","heading").apply { margin(14.0,5.0) }, settingsPanel())
        } else center.children.add(results)
        last?.let(::paint)
        dirty.set(true)
    }

    private fun hero(): Node {
        val title = column(label("Видео, плейлист или канал","heading"),
            label("Вставьте ссылку или перетащите её в окно","meta"), gap=8.0)
        return row(title.grow(), emblem(), gap=6.0).apply { padding=Insets(0.0,14.0,0.0,6.0) }
    }

    private fun chooseFolder() {
        val choose = DirectoryChooser().apply {
            title = "Выбрать папку загрузок"
            generateSequence(Path.of(folder)) { it.parent }.firstOrNull { Files.isDirectory(it) }?.let { initialDirectory=it.toFile() }
        }
        val newValue = choose.showDialog(stage) ?: return
        folder = newValue.absolutePath
        preference("folder",folder)
        layout()
    }

    private fun updateFolder(audio: Boolean) {
        val base = Path.of(folder)
        val path = if (audio) base.resolve(AUDIO_FOLDER) else base
        if (destination.tooltip?.text == path.toString()) return
        destination.text = (base.parent?.relativize(path) ?: path).toString()
        destination.accessibleText = "Папка загрузки · $path"
        destination.tooltip = Tooltip(path.toString())
    }

    private fun form(): Node {
        val paste = tool("Вставить ссылку",Sign.PASTE) { paste() }.apply { id = "paste" }
        val clear = tool("Очистить",Sign.STOP) { input.clear();input.requestFocus() }
        clear.visibleProperty().bind(input.textProperty().isNotEmpty)
        clear.managedProperty().bind(clear.visibleProperty())
        val field = row(icon(Sign.LINK),input.grow(),clear,paste,gap=10.0).styled("entry")
        updateFolder(isAudioLimit(quality))
        val picker = ComboBox<String>().apply {
            items.addAll(qualities.map(::qualityName))
            selectionModel.select(qualities.indexOf(quality))
            id="quality"
            accessibleText="Качество видео или аудио M4A, MP3"
            minWidth=Region.USE_PREF_SIZE
            selectionModel.selectedIndexProperty().addListener { _, _, index ->
                quality = qualities.getOrNull(index.toInt()) ?: return@addListener
                preference("quality", quality)
                updateFolder(isAudioLimit(quality))
                option = currentVideo?.preferred(quality)
                last?.let(::paint)
            }
        }
        val check = button("",Sign.SEARCH,"primary") { checkInput() }.apply {
            id = "inspect"
            textProperty().bind(javafx.beans.binding.Bindings.`when`(input.textProperty().isEmpty)
                .then("Вставить и проверить").otherwise("Проверить ссылку"))
        }
        val options = row(icon(Sign.TUNE), label("Формат","meta"),picker,space(),destination,check,gap=10.0)
        return column(field, options, gap=16.0).styled("panel")
    }
    private fun paste() {
        val clip = Clipboard.getSystemClipboard()
        val value = clip.url ?: clip.string.orEmpty()
        if (value.isBlank()) { message("В буфере обмена нет ссылки");return }
        input.text = value.trim().take(Links.INPUT_LIMIT)
        input.positionCaret(input.length)
        input.requestFocus()
    }
    private fun checkInput() {
        if (input.text.isBlank()) paste()
        if (input.text.isBlank()) return
        val link = Links.firstPasted(sequenceOf(input.text))
        if (link == null) { message("Не удалось распознать ссылку на запись или подборку");return }
        fun check() {
            // Drop old selections immediately, including a snapshot already queued on the FX thread.
            lookupGeneration++
            marked.clear()
            catalogPage = 0
            input.text = link.original
            last = last?.copy(source=link.canonical, busy=true, following=false, error="", video=null,
                catalog=Page(emptyList(),0,0), heading="")
            last?.let(::paint)
            queue.action { inspect(link.canonical) }
        }
        if (last?.following == true) confirm("Прервать поиск в текущем списке?", "Добавленные загрузки продолжатся.",
            "Проверить новую ссылку") { check() }
        else check()
    }

    private fun paint(data: Snapshot) {
        val shelf = data.shelf
        if (shelf.filter != visibleFilter) return
        results.isDisable = false
        downloads.text = if (shelf.active > 0) "Загрузки   ${shelf.active}" else "Загрузки"
        // Keep the open picker attached while a fast playlist invalidates the history.
        if (current == View.SETTINGS || choosingLayout) return
        results.spacing = if (current == View.DOWNLOADS && downloadLayout == DownloadLayout.LIST) 4.0 else 10.0
        meters.clear()
        val nodes = mutableListOf<Node>()
        if (current == View.DOWNLOADS) {
            nodes += history(data)
        } else {
            updateFolder(isAudioLimit(quality) || data.video?.options?.isEmpty()==true)
            if (data.source.isNotEmpty()) nodes += inspection(data)
            if (shelf.waiting.isNotEmpty()) {
                nodes += row(label(if (shelf.active > 0) "Скачиваются" else "На паузе","section"),space(),button("Все загрузки",Sign.NEXT,"link") { navigate(View.DOWNLOADS) })
                nodes += shelf.waiting.map { card(it,false) }
            }
            if (shelf.recent.isNotEmpty()) {
                nodes += row(icon(Sign.CLOCK),label("Недавние","section"),space(),button("Все",Sign.NEXT,"link") { navigate(View.DOWNLOADS) })
                nodes += shelf.recent.map { card(it,false) }
            } else if (data.source.isEmpty() && shelf.active == 0) {
                nodes += services()
            }
        }
        results.children.setAll(nodes)
    }

    private fun services(): Node {
        val flow = FlowPane(10.0,10.0)
        val providers = listOf("YouTube" to "#ff656d", "VK Видео" to "#589bff", "RUTUBE" to "#a790ff",
            "Instagram" to "#ff87be", "Дзен" to "#a7adc4", "TikTok" to "#42d5d6",
            "ОК" to "#f4974c", "Mail.ru" to "#ffba4d", "Яндекс" to "#f46d6e")
        for ((name, color) in providers) {
            flow.children.add(label(name,"provider").apply { graphic=Circle(4.0,Color.web(color));graphicTextGap=8.0 })
        }
        return column(label("Площадки","section"),flow,gap=15.0).styled("services")
    }

    private fun inspection(data: Snapshot): Node {
        val content = VBox(13.0).styled("panel")
        val url = data.source
        if (yandexMusicLink(url) == url) {
            val open = button("Открыть в браузере",Sign.NEXT,"pill") {
                queue.action {
                    if (windows) java.awt.Desktop.getDesktop().browse(java.net.URI(url))
                    else openLinux(url)
                }
            }.apply { id="openMusic"; tooltip=Tooltip(url) }
            content.children.addAll(row(icon(Sign.AUDIO),label("Яндекс Музыка","section"),space(),open),
                label("Для прослушивания без интернета сохраните запись в официальном приложении Яндекс Музыки.","meta").apply { isWrapText=true })
            return content
        }
        val playlist = Links.firstSupported(input.text)?.takeIf { it.canonical == url }?.playlist
        if (playlist != null && playlist != url) {
            content.children.add(button("Открыть плейлист",Sign.LIST,"link") { input.text=playlist;checkInput() })
        }
        if (data.busy) {
            content.children.add(row(ProgressIndicator().apply { setMaxSize(20.0,20.0) },
                label(if (data.following) "Добавляем новые записи в очередь…" else if (Links.collection(url))
                    "Читаем список…" else "Получаем варианты качества…","meta"),space(),
                button("Остановить", Sign.STOP) { queue.action { cancelLookup() } }))
        }
        if (data.error.isNotBlank()) {
            // The form's check button and Enter retry the current input, including any edits.
            content.children.add(label(data.error,"bad").apply {
                id = "lookupError"
                isWrapText = true
            })
        }
        data.video?.let { video ->
            if (currentVideo != video) {
                currentVideo = video
                option = video.preferred(quality)
            }
            content.children.add(label(video.title,"section").apply { isWrapText=true })
            val audio = isAudioLimit(quality) || video.options.isEmpty()
            if (audio && video.audio == null) {
                content.children.add(label("У этой записи нет доступной аудиодорожки. Выберите формат видео.","bad").apply {
                    id="noAudio"; isWrapText=true
                })
                return@let
            }
            val track = if (audio) video.preferred(quality) else null
            val choice = if (track != null) {
                row(icon(Sign.AUDIO), label(track.label + (if (track.bytes>0) " · ≈ " + byteLabel(track.bytes) else ""),"tag"))
            } else ComboBox<String>().apply {
                items.addAll(video.options.map {
                    it.label + " · " + it.ext.uppercase() + (if (it.bytes>0) " · ≈ " + byteLabel(it.bytes) else "") +
                        if (it.silent) " · Без звука" else ""
                })
                selectionModel.select(video.options.indexOf(option))
                setOnAction { option = video.options.getOrNull(selectionModel.selectedIndex) }
                maxWidth = 390.0
                accessibleText="Доступные форматы"
            }
            content.children.add(row(label(video.platform,"meta"),choice,space(),
                button(if (audio) "Скачать аудио" else "Скачать",Sign.DOWN,"primary") {
                    val chosen = track ?: option?.takeUnless { it.isAudio } ?: return@button
                    val path = folder
                    queue.action { enqueueVideo(video, chosen, path) }
                }.apply { id="download" }))
        }
        if (data.catalog.rows.isNotEmpty()) {
            val page = data.catalog
            val chosen = button("Скачать выбранные · ${marked.size}",sign=Sign.CHECK,kind="muted") {
                val list = marked.values.toList()
                val path = folder
                val q = quality
                marked.clear()
                queue.action { enqueueList(url,path,q,list) }
            }
            chosen.show(marked.isNotEmpty())
            content.children.add(row(label(data.heading.ifBlank { collectionTitle(url) },"section").grow(),
                label(page.count.toString(),"count"),chosen,
                button(if (isAudioLimit(quality)) "Скачать всё аудио" else "Скачать весь список",Sign.DOWN,"primary") {
                    val path = folder
                    val q = quality
                    queue.action { enqueueList(url,path,q) }
                }.apply { id="downloadAll"; isDisable=data.following }))
            page.rows.forEachIndexed { index, item ->
                val select = CheckBox().apply {
                    isSelected = marked.containsKey(item.url)
                    accessibleText = item.title
                    setOnAction {
                        if (isSelected) marked[item.url] = item else marked.remove(item.url)
                        chosen.text="Скачать выбранные · ${marked.size}"
                        chosen.show(marked.isNotEmpty())
                    }
                }
                content.children.add(row(select,label((page.index*PAGE_SIZE+index+1).toString(),"small"),
                    label(item.title).grow().apply { tooltip=Tooltip(item.title);setOnMouseClicked { select.fire() } },
                    label(if (item.duration > 0) "%d:%02d".format(item.duration/60,item.duration%60) else "","small")))
            }
            if (page.count > PAGE_SIZE) content.children.add(pager(page) {
                catalogPage=it; dirty.set(true);scroll.vvalue=0.0
            })
        }
        content.show(content.children.isNotEmpty())
        return content
    }

    private fun pager(page: Page<*>, move: (Int) -> Unit): Node = row(space(),
        tool("Предыдущая страница",Sign.BACK) { move(page.index - 1) }.apply { isDisable=page.index==0 },
        label("${page.index+1} из ${(page.count+PAGE_SIZE-1)/PAGE_SIZE}","meta"),
        tool("Следующая страница",Sign.NEXT) { move(page.index + 1) }.apply { isDisable=!page.hasNext },space())

    private fun layoutPicker() = ComboBox<String>().apply {
        id = "downloadLayout"
        accessibleText = "Вид загрузок"
        items.addAll(DownloadLayout.entries.map { it.label })
        selectionModel.select(downloadLayout.ordinal)
        minWidth = Region.USE_PREF_SIZE
        setOnShowing { choosingLayout = true }
        setOnHidden {
            choosingLayout = false
            if (current == View.DOWNLOADS) dirty.set(true)
        }
        selectionModel.selectedIndexProperty().addListener { _, _, index ->
            val next = DownloadLayout.entries.getOrNull(index.toInt()) ?: return@addListener
            if (next != downloadLayout) {
                downloadLayout = next
                preference("downloadLayout", next.name)
                if (current == View.DOWNLOADS) last?.let(::paint)
            }
        }
    }

    private fun filterPicker() = row(gap=2.0).apply {
        style = "-fx-background-color: -surface; -fx-background-radius: 24; -fx-padding: 3;"
        for (next in MediaFilter.entries) {
            val chosen = historyFilter == next
            children.add(button(next.label,kind=if (chosen) "pill" else "quiet") {
                if (historyFilter == next) return@button
                historyFilter = next
                selected.clear()
                historyPage = 0
                scroll.vvalue = 0.0
                // Never expose old rows/actions under the new filter while the DB reloads.
                results.isDisable = true
                dirty.set(true)
                if (loading.compareAndSet(false,true)) refresh()
            }.apply {
                id = "filter" + next.name.lowercase().replaceFirstChar { it.uppercase() }
                accessibleText = next.label + if (chosen) ", выбрано" else ""
                style = "-fx-background-radius: 20; -fx-padding: 6 15; -fx-font-size: 14px;"
            })
        }
    }

    private fun history(data: Snapshot): List<Node> {
        val page = data.shelf.history
        val filter = data.shelf.filter
        val scope = if (filter == MediaFilter.ALL) "" else " · " + filter.label
        val content = mutableListOf<Node>()
        val header = row(label("Загрузки","heading"),label(page.count.toString(),"count"),space(),gap=10.0)
        if (data.shelf.paused > 0) header.children.add(tool("Продолжить все" + scope,Sign.PLAY) {
            queue.action { resume(filter=filter) }
        })
        if (data.shelf.active > 0) header.children.add(tool("Приостановить все" + scope,Sign.PAUSE) {
            queue.action { pauseAll(filter) }
        })
        if (data.shelf.active > 0) header.children.add(tool("Отменить все" + scope,Sign.STOP) {
            val subject = if (filter == MediaFilter.ALL) "" else " в разделе «${filter.label}»"
            confirm("Отменить активные загрузки$subject?", "Готовые файлы останутся на устройстве.", "Отменить загрузки") {
                queue.action { cancelAll(filter) }
            }
        })
        header.children.add(layoutPicker())
        val audio = filter == MediaFilter.AUDIO
        header.children.add(tool(if (audio) "Открыть папку «Аудио»" else "Открыть папку",Sign.FOLDER) { openDirectory(audio) })
        header.margin(8.0)
        content += header
        val actions = row(filterPicker(),space()).apply { margin(0.0,8.0) }
        if (selected.isNotEmpty()) {
            actions.children.addAll(button("Удалить · ${selected.size}",Sign.CLEAR,"danger") { remove(selected.toSet()) },
                tool("Снять выделение",Sign.STOP) { selected.clear(); paint(data) })
        }
        content += actions
        if (page.count == 0) {
            content += column(emblem(),label(if (filter==MediaFilter.ALL) "Загрузок пока нет" else "${filter.label} пока нет","section"),
                label("Вставьте ссылку на главном экране","meta"),
                button("На главную",Sign.BACK,"pill") { back() },gap=16.0).apply {
                alignment=Pos.CENTER; padding=Insets(40.0)
            }
        }
        content += page.rows.map { card(it,true) }
        if (page.count > PAGE_SIZE) content += pager(page) { historyPage=it;dirty.set(true);scroll.vvalue=0.0 }
        return content
    }

    private val thumbnails = object: LinkedHashMap<String,Image>(48,0.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,Image>?) = size > 48
    }
    private fun thumbnail(item: Item, wide: Boolean): Node {
        val t = item.task
        val finished = t.stage == Stage.FINISHED
        val width = if (wide) 148.0 else 96.0
        val height = width * 9.0 / 16.0
        val thumb = StackPane(icon(if (t.isAudio) Sign.AUDIO else if (finished) Sign.PLAY else Sign.DOWN)).styled("cover").apply {
            setMinSize(width,height);setMaxSize(width,height)
            clip = Rectangle(width,height).apply { arcWidth=20.0; arcHeight=20.0 }
        }
        val image = queue.cache.resolve(t.id+".jpg")
        if (finished && !t.isAudio && Files.isRegularFile(image)) {
            val picture = thumbnails.getOrPut(t.id) { Image(image.toUri().toString(),true) }
            thumb.children.add(ImageView(picture).apply { fitWidth=width;fitHeight=height })
        }
        if (finished) {
            thumb.cursor=Cursor.HAND
            thumb.setOnMouseClicked { openFile(item) }
        }
        return thumb
    }

    private fun meter(t: Transfer, sub: Label, thin: Boolean): ProgressBar {
        val saved = if (t.bytes > 0) (t.partialBytes.toDouble() / t.bytes).coerceIn(0.0, 1.0) else 0.0
        val bar = ProgressBar(saved).apply {
            maxWidth = Double.MAX_VALUE
            accessibleText = "Ход загрузки · " + t.title
            if (thin) {
                minHeight = 3.0
                prefHeight = 3.0
                maxHeight = 3.0
            }
        }
        if (t.stage == Stage.FETCHING) {
            val update = {
                queue.progress[t.id]?.let { p ->
                    sub.text = listOfNotNull(p.label, p.speedLabel).joinToString("   ·   ")
                    bar.progress = if (p.percent < 0) ProgressBar.INDETERMINATE_PROGRESS else p.percent / 100.0
                }
                Unit
            }
            meters[t.id] = update
            update()
        }
        return bar
    }

    private fun card(item: Item, full: Boolean): Node {
        val t = item.task
        val thin = full && downloadLayout == DownloadLayout.LIST
        val nodes = row(gap = if (thin) 8.0 else 14.0).styled("card")
        if (thin) {
            nodes.styleClass.add("download-line")
            nodes.style = "-fx-padding: 2 10; -fx-background-radius: 9;"
        }
        if (full && !t.reserved) {
            nodes.children.add(CheckBox().apply {
                isSelected = t.id in selected
                accessibleText="Выбрать " + t.title
                setOnAction {
                    if (isSelected) selected.add(t.id) else selected.remove(t.id)
                    last?.let(::paint)
                }
            })
        }
        if (!thin) nodes.children.add(thumbnail(item, full && downloadLayout == DownloadLayout.CARDS))
        val title = label(t.title,"value").apply {
            tooltip = Tooltip(t.title).apply { isWrapText = true; maxWidth = 540.0 }
            minWidth = 0.0
            maxWidth = Double.MAX_VALUE
        }
        if (t.isAudio && thin) title.graphic = icon(Sign.AUDIO)
        val source = platformName(t.url) + if (t.isAudio) " · " + t.ext.uppercase() else ""
        val sub = label(source + "   ·   " + when(t.stage) {
            Stage.FINISHED -> byteLabel(t.bytes)
            Stage.FAILED -> item.error
            Stage.CANCELED -> "Отменено"
            else -> t.status
        }, if (t.stage==Stage.FAILED) "bad" else "small").apply {
            isWrapText = !thin && t.stage == Stage.FAILED
            if (thin) {
                // Reserve the byte counter even when a title is much wider than the window.
                minWidth = when (t.stage) {
                    Stage.FETCHING -> 300.0
                    Stage.PAUSED -> 270.0
                    else -> 150.0
                }
                maxWidth = 320.0
                alignment = Pos.CENTER_RIGHT
                tooltip = Tooltip().also { it.textProperty().bind(textProperty()) }
            }
        }
        val details = if (thin) column(row(title.grow(),sub),gap=4.0) else column(title,sub,gap=6.0)
        val texts = details.grow().apply {
            minWidth = 0.0
            if (thin) alignment = Pos.CENTER_LEFT
        }
        if (t.stage == Stage.FETCHING || thin && t.stage == Stage.PAUSED) {
            texts.children.add(meter(t, sub, thin))
        }
        nodes.children.add(texts)
        fun transferAction(text: String, sign: Sign, action: () -> Unit) =
            (if (thin) button(text,sign,"link",action) else tool(text,sign,action)).apply {
                accessibleText = text
                accessibleHelp = t.title
            }
        when {
            t.active -> {
                nodes.children.add(transferAction("Пауза",Sign.PAUSE) { queue.action { pause(t.id) } })
                nodes.children.add(discardButton(t))
            }
            t.stage == Stage.PAUSED -> {
                nodes.children.add(transferAction("Продолжить",Sign.PLAY) { queue.action { resume(t.id) } })
                nodes.children.add(discardButton(t))
            }
            t.stage == Stage.FINISHED -> {
                nodes.children.addAll(tool(if (t.isAudio) "Открыть аудио" else "Открыть видео",Sign.PLAY) { openFile(item) },
                    tool("Скопировать файл для отправки",Sign.SHARE) { openFile(item, true) })
            }
            else -> nodes.children.add(tool("Повторить",Sign.REPEAT) { queue.action { retry(t.id) } })
        }
        if (full && !t.reserved) nodes.children.add(tool("Удалить",Sign.CLEAR) { remove(setOf(t.id)) })
        return nodes
    }

    private fun discardButton(t: Transfer) = tool("Отменить",Sign.STOP) {
        confirm("Отменить загрузку?", "Скачанная часть будет удалена.", "Отменить загрузку") {
            queue.action { cancel(t.id) }
        }
    }

    private fun openFile(item: Item, copy: Boolean = false) {
        queue.action {
            try {
                val file = verifiedFile(item)
                if (copy) Platform.runLater {
                    val payload = ClipboardContent().apply { putFiles(listOf(file.toFile())) }
                    message(if (Clipboard.getSystemClipboard().setContent(payload))
                        "Файл скопирован. Вставьте его в чат через Ctrl+V" else "Не удалось скопировать файл")
                } else openPath(file)
            } catch (_: Exception) { message("Файл перемещён, заменён или недоступен") }
        }
    }

    private fun openDirectory(audio: Boolean) {
        val target = folder
        queue.action { openPath(Path.of(prepareDirectory(target,audio))) }
    }

    private fun openPath(file: Path) {
        if (windows) java.awt.Desktop.getDesktop().open(file.toFile())
        else openLinux(file.toString())
    }

    private fun openLinux(target: String) {
        val opener = Path.of("/usr/bin/xdg-open")
        if (!Files.isExecutable(opener)) throw UserProblem("Для открытия файлов и ссылок установите xdg-utils.")
        ProcessBuilder(opener.toString(), target).redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
    }

    private fun remove(ids: Set<String>) {
        val check = CheckBox("Удалить также файлы с устройства")
        confirm("Удалить записи · ${ids.size}?", "По умолчанию файлы останутся в папке загрузок.", "Удалить",check) {
            val delete = check.isSelected
            selected.removeAll(ids)
            queue.action { remove(ids, delete) }
        }
    }

    private fun dismiss() {
        root.children.remove(modal)
        modal=null
        border.isDisable=false
    }
    private fun confirm(title: String, hint: String, ok: String, extra: Node? = null, accept: () -> Unit) {
        val panel = column(label(title,"section"),label(hint,"meta").apply { isWrapText=true },gap=18.0).styled("panel")
        if (extra != null) panel.children.add(extra)
        val cancel = button("Назад") { dismiss() }
        panel.children.add(row(space(),cancel,button(ok,kind="danger") { dismiss();accept() }))
        panel.maxWidth=500.0
        panel.maxHeight=Region.USE_PREF_SIZE
        border.isDisable=true
        modal = StackPane(panel).styled("shade").also { root.children.add(it) }
        cancel.requestFocus()
    }

    private fun settingsPanel(): Node {
        fun toggle(title: String, key: String, value: Boolean, update: (Boolean) -> Unit) =
            CheckBox(title).apply {
                isSelected=value
                setOnAction { update(isSelected);preference(key,isSelected) }
            }
        return column(label("Папка загрузок","section"),row(
            label(folder,"meta").grow().apply { tooltip=Tooltip(folder) },
            button("Изменить",Sign.FOLDER,"pill") { chooseFolder() }),
            label("Новая папка применяется к следующим загрузкам.","small"),
            Separator(),
            toggle("Загружать два файла одновременно","parallel",parallel) {
                parallel=it
                val count=if(it) 2 else 1
                queue.action { setParallel(count) }
            },
            row(label("Вид загрузок"),space(),layoutPicker()),
            toggle("Плавные переходы","motion",motion) { motion=it },
            toggle("Светлая тема","light",light) { light=it;theme() },
            Separator(), label("Ctrl+L   Перейти к ссылке      ·      Ctrl+J   Открыть загрузки      ·      Esc   Назад","small"),
            label("YouKach 1.0.2   ·   " + if (windows) "Windows x64" else "Linux x64","meta"),
            gap=17.0).styled("panel")
    }
    fun close() { tick.stop();queue.close() }
}
