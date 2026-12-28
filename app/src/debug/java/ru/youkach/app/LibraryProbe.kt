package ru.youkach.app

import android.app.Instrumentation
import androidx.core.content.edit
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.MotionEvent
import android.view.InputDevice
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.util.UnstableApi
import java.io.File

/** On an empty emulator library, open the real row and check the decoded frame and back stack. */
@androidx.annotation.OptIn(UnstableApi::class)
class LibraryProbe : Instrumentation() {
    private val result = Bundle()
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val prefs = targetContext.getSharedPreferences("options", android.content.Context.MODE_PRIVATE)
        val old = prefs.all.filterKeys { it in setOf("downloadView", "audioMode", "mp3", "limit") }
        try {
            TransferDatabase(targetContext).use { db ->
                val app = targetContext.applicationContext as YouKach
                check(app.folders.current.name == "YouKachQA" && db.load().isEmpty())
                prefs.edit {
                    putString("downloadView", DownloadView.CARDS.name)
                    putBoolean("audioMode", false)
                    putInt("limit", 0)
                }
                val file = File.createTempFile("test", ".mp4", app.cacheDir)
                try {
                    file.writeBytes(app.assets.open("check.mp4").use { it.readBytes() })
                    val task = Transfer(Links.WATCH+"abcdefghijk", "Тестовый ролик", "18", 180, "mp4",
                        file.length(), stage = Stage.FINISHED)
                    val uri = saveVideo(app, file, task).first
                    val records = listOf("Тестовый ролик", "Второй ролик", "Ещё одно видео").map { title ->
                        task.copy(id = java.util.UUID.randomUUID().toString(), title = title, uri = uri.toString())
                    }
                    try {
                        db.write(records.asReversed(), false)
                        exercise(app.queue) {
                            until("database") { db.load() == listOf(records.last()) }
                            val contents = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                            check(contents.contentEquals(file.readBytes()))
                            result.putString("keptVideo", "PASS")
                            result.putString("historyDeletion", "PASS")
                        }
                        until("deletedRow") { db.load().isEmpty() }
                        check(app.contentResolver.query(uri, arrayOf("_id"), null, null, null)?.use { it.count == 0 } == true)
                        result.putString("fileDeletion","PASS")
                        check(!Engine.ready)
                        result.putString("engineIdle", "PASS")
                    } finally {
                        db.write(records,true)
                        app.contentResolver.delete(uri, null, null)
                    }
                } finally { file.delete() }
            }
            result.putString("check","PASS")
        } catch (e: Exception) {
            result.putString("check", "FAILED " + e.javaClass.simpleName)
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "LibraryProbe.kt" }.toString())
        } finally {
            prefs.edit(commit = true) {
                for (key in listOf("downloadView", "audioMode", "mp3", "limit")) remove(key)
                for ((key, value) in old) when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                }
            }
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    private fun until(label:String, ready:()->Boolean) {
        result.putString("phase",label)
        val deadline = SystemClock.elapsedRealtime()+120_000L
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(350)
        }
    }

    private fun findText(label: String, node: AccessibilityNodeInfo? = uiAutomation.rootInActiveWindow, exact: Boolean = false): Rect? {
        node ?: return null
        val match = if (exact) node.text?.toString() == label else
            node.text?.contains(label) == true || node.contentDescription?.toString() == label
        if (node.isVisibleToUser && match) {
            // The description belongs to the glyph. Compare and tap the clickable parent,
            // whose touch target includes the padding around the glyph.
            var target: AccessibilityNodeInfo = node
            if (label == "Открыть видео" || label == "Поделиться видео") {
                while (!target.isClickable) target = target.parent ?: return null
            }
            val rect = Rect()
            target.getBoundsInScreen(rect)
            if (!rect.isEmpty) return rect
        }
        for (index in 0 until node.childCount) findText(label, node.getChild(index), exact)?.let { return it }
        return null
    }

    private fun tap(bounds: Rect, hold: Boolean = false) {
        val start = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { sendPointerSync(event) } finally { event.recycle() }
            if (hold && action == MotionEvent.ACTION_DOWN) {
                SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 1400)
            } else SystemClock.sleep(80)
        }
    }

    private fun capture(name:String) {
        SystemClock.sleep(1200)
        val shot=checkNotNull(uiAutomation.takeScreenshot())
        try {
            File(targetContext.cacheDir, "$name.png").outputStream().use {
                check(shot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { shot.recycle() }
    }

    // A monitor belongs to one launch. Never reuse the first player after returning home.
    private fun openPlayer(label: String): PlayerActivity {
        val monitor = addMonitor(PlayerActivity::class.java.name, null, false)
        try {
            tap(checkNotNull(findText(label)))
            return checkNotNull(monitor.waitForActivityWithTimeout(120_000)) as PlayerActivity
        } finally {
            removeMonitor(monitor)
        }
    }

    private fun pickFormat(home: MainActivity) {
        fun choose(from: String, to: String) {
            tap(checkNotNull(findText(from, exact = true)))
            until("picker") { findText(to, exact = true) != null }
            if (from == "Лучшее") capture("audio-choice")
            tap(checkNotNull(findText(to, exact = true)))
            until("selected") { home.hasWindowFocus() && findText(to, exact = true) != null && findText(from, exact = true) == null }
        }
        choose("Лучшее", "Аудио MP3")
        capture("audio-home")
        choose("Аудио MP3", "Аудио M4A")
        choose("Аудио M4A", "Лучшее")
        runOnMainSync {
            val model = androidx.lifecycle.ViewModelProvider(home)[ScreenModel::class.java]
            val high = Option("hi", 1080, "mp4", 3, false)
            val low = Option("lo", 480, "mp4", 1, false)
            val example = Video(Links.WATCH + "abcdefghijk", "Тест", null, 2, listOf(high,low), audioOption())
            check(model.downloadLimit == 0)
            model.video = example.copy(options = emptyList())
            check(model.audioMode && model.option?.isAudio == true && !model.preferAudio)
            model.video = example
            check(!model.audioMode && model.option == high)
            model.chooseVideoOption(low)
            model.setFormat(AUDIO_MP3_LIMIT)
            check(model.option?.ext == "mp3")
            model.chooseAudio(false)
            check(model.option == low)
            model.setFormat(AUDIO_LIMIT)
            check(model.option?.ext == "m4a")
            model.video = example.copy(audio = null)
            check(model.option == null)
            model.setFormat(0)
            check(model.option == high)
            model.video = null
        }
        result.putString("picker", "PASS")
    }

    private fun exercise(queue: TransferQueue, checkKept: () -> Unit) {
        val home = startActivitySync(Intent(targetContext,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            until("home") { home.hasWindowFocus() && findText("Недавние") != null && findText("Ещё одно видео") != null }
            until("recentFrame") { findText("Кадр из видео") != null && findText("00:02") != null }
            check(findText("Видео в телефоне") == null && findText("MSS9LN") == null)
            check(findText("Поделиться видео") != null)
            tap(checkNotNull(findText("Все", exact = true)))
            until("all") { findText("Свернуть", exact = true) != null && findText("Вид загрузок") == null }
            check(findText("Видео, плейлист или канал") != null)
            result.putString("inlineLibrary", "PASS")
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            until("returnHome") { findText("Все", exact = true) != null && findText("Кадр из видео") != null }
            capture("recent")
            pickFormat(home as MainActivity)
            val recent = openPlayer("Тестовый ролик")
            until("recentPlayer") { recent.hasWindowFocus() }
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            until("recentBack") { home.hasWindowFocus() && findText("Недавние") != null }
            result.putString("recentNavigation", "PASS")
            val recentTask = queue.items.value.first()
            runOnMainSync {
                queue.change(recentTask.copy(stage = Stage.FETCHING, uri = ""), persist = false)
                queue.report(recentTask.id, DownloadProgress(84_000_000, 120_000_000, bytesPerSecond = 8_400_000))
            }
            until("showActive") { findText("8,4 МБ/с") != null && findText("84 МБ из 120 МБ") != null }
            check(findText("70%") != null)
            capture("home-active")
            tap(checkNotNull(findText("Скачиваются")))
            until("collapsed") { findText("8,4 МБ/с") == null }
            tap(checkNotNull(findText("Скачиваются")))
            until("expanded") { findText("8,4 МБ/с") != null }
            result.putString("liveSpeed", "PASS")
            tap(checkNotNull(findText("Загрузки")))
            until("downloads") { findText("Вид загрузок") != null }
            runOnMainSync { queue.report(recentTask.id, null); queue.change(recentTask, persist = false) }
            result.putString("downloadButton","PASS")
            until("button") { home.hasWindowFocus() && findText("Открыть видео")!=null }
            val item = queue.items.value.first()
            val sample = DownloadProgress(24_600_000, 120_000_000)
            runOnMainSync {
                queue.change(item.copy(stage = Stage.FETCHING, uri = ""), persist = false)
                queue.report(item.id, sample)
            }
            until("progress") { findText(sample.label) != null }
            capture("progress")
            result.putString("byteLabel", sample.label)
            runOnMainSync {
                queue.report(item.id, null)
                queue.change(item, persist = false)
            }
            until("frame") { findText("Кадр из видео") != null && findText("00:02") != null }
            result.putString("firstFrame", "PASS")
            val prefs = targetContext.getSharedPreferences("options", android.content.Context.MODE_PRIVATE)
            fun checkActions(view: String) {
                until(view) { findText("Открыть видео") != null && findText("Поделиться видео") != null }
                val root = checkNotNull(uiAutomation.rootInActiveWindow)
                val play = checkNotNull(findText("Открыть видео", root))
                val share = checkNotNull(findText("Поделиться видео", root))
                result.putString(view, "play=${play.toShortString()} share=${share.toShortString()}")
                check(kotlin.math.abs(play.width() - share.width()) <= 1 && play.height() == share.height())
                check(play.right <= share.left)
            }
            checkActions("cardActions")
            capture("downloads")
            // Rows can move vertically when a filter changes the scroll anchor.
            // Compare preview widths and action sizes, independent of which row is first.
            val cardWidth = checkNotNull(findText("Кадр из видео")).width()
            result.putInt("cardWidth", cardWidth)
            fun chooseView(name: String) {
                tap(checkNotNull(findText("Вид загрузок")))
                until("viewMenu") { findText(name) != null }
                tap(checkNotNull(findText(name)))
                until("viewDismissed") { home.hasWindowFocus() && findText(name) == null }
            }
            chooseView("Компактный список")
            until("compact") {
                prefs.getString("downloadView", null) == DownloadView.COMPACT.name && findText("Кадр из видео")?.let { it.width() in 1 until cardWidth } == true
            }
            checkActions("listActions")
            capture("compact")
            result.putInt("compactWidth", checkNotNull(findText("Кадр из видео")).width())
            chooseView("Тонкий список")
            until("slim") {
                prefs.getString("downloadView", null) == DownloadView.LIST.name &&
                    findText("Открыть видео") != null && findText("Кадр из видео") == null
            }
            checkActions("slimActions")
            val saved = queue.items.value.take(2)
            runOnMainSync {
                queue.change(saved[0].copy(stage = Stage.FETCHING, uri = ""), persist = false)
                queue.report(saved[0].id, DownloadProgress(24_600_000, 120_000_000, bytesPerSecond = 2_500_000))
                queue.change(saved[1].copy(stage = Stage.PAUSED, uri = "", bytes = 120_000_000, partialBytes = 70_000_000), persist = false)
            }
            until("slimControls") {
                findText("Пауза") != null && findText("Продолжить") != null &&
                    findText("На паузе") != null && findText("2,5 МБ/с") != null
            }
            capture("slim")
            runOnMainSync {
                queue.change(saved[0].copy(selector = AUDIO_MP3_SELECTOR, ext = "mp3", stage = Stage.FETCHING, uri = ""), persist = false)
                queue.report(saved[0].id, DownloadProgress(24_600_000, conversion = "MP3"))
                queue.change(saved[1].copy(selector = AUDIO_SELECTOR, ext = "m4a", stage = Stage.PAUSED, uri = "",
                    bytes = 120_000_000, partialBytes = 70_000_000), persist = false)
            }
            until("audioReady") { findText("Аудио MP3") != null }
            tap(checkNotNull(findText("Аудио", exact = true)))
            until("audioFilter") { findText("Аудио MP3") != null && findText("Открыть видео") == null }
            capture("encoding")
            tap(checkNotNull(findText("Видео", exact = true)))
            until("videoFilter") { findText("Аудио MP3") == null && findText("Открыть видео") != null }
            tap(checkNotNull(findText("Все", exact = true)))
            until("mixed") { findText("Аудио MP3") != null && findText("Открыть видео") != null }
            result.putString("filters","PASS")
            runOnMainSync {
                queue.report(saved[0].id, null)
                for (entry in saved) queue.change(entry, persist = false)
            }
            until("slimRestored") { findText("Продолжить") == null }
            result.putString("slim","PASS")
            result.putString("equalActions","PASS")
            chooseView("Крупные карточки")
            until("cards") {
                val restored = findText("Кадр из видео")?.width() ?: 0
                result.putInt("restoredWidth", restored)
                prefs.getString("downloadView", null) == DownloadView.CARDS.name && restored == cardWidth
            }
            checkActions("restoredActions")
            result.putString("switch","PASS")
            val screen = openPlayer("Открыть видео")
            until("video") {
                var ready=false
                runOnMainSync {
                    val exo=screen.player
                    if ((exo?.videoDecoderCounters?.renderedOutputBufferCount ?: 0)>0 && screen.hasWindowFocus()) {
                        exo?.pause()
                        ready=true
                    }
                }
                ready
            }
            capture("playing")
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            until("back") { home.hasWindowFocus() && findText("Открыть видео")!=null }
            exerciseSelection(queue, checkKept)
        } finally {
            runOnMainSync { home.finish() }
        }
    }

    private fun exerciseSelection(queue: TransferQueue, checkKept: () -> Unit) {
        fun press(label: String, hold: Boolean = false, exact: Boolean = false) {
            until(label) { findText(label, exact = exact) != null }
            tap(checkNotNull(findText(label, exact = exact)), hold)
        }
        press("Тестовый ролик", hold = true)
        until("longPress") { findText("Выбрано 1") != null }
        press("Все", exact = true)
        until("selectAll") { findText("Выбрано 3") != null }
        press("Ещё одно видео")
        until("toggle") { findText("Выбрано 2") != null }
        capture("selection")
        press("Удалить выбранное")
        until("confirm") { findText("Только из списка") != null }
        capture("confirmation")
        press("Отмена", exact = true)
        until("cancel") { findText("Выбрано 2") != null && findText("Только из списка") == null }
        check(queue.items.value.size == 3)
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        until("backClears") { findText("Открыть видео") != null && findText("Выбрано") == null }
        press("Тестовый ролик", hold = true)
        until("selectAgain") { findText("Выбрано 1") != null }
        press("Второй ролик")
        until("multiple") { findText("Выбрано 2") != null }
        press("Удалить выбранное")
        press("Только из списка")
        until("removed") { queue.items.value.singleOrNull()?.title == "Ещё одно видео" && findText("Открыть видео") != null }
        result.putString("multiSelect", "PASS")
        checkKept()
        press("Ещё одно видео", hold = true)
        press("Удалить выбранное")
        press("Из списка и с устройства")
        until("confirmFile") { findText("Удалить видео с устройства?") != null }
        capture("remove-file")
        press("Отмена", exact = true)
        until("cancelFile") { findText("Удалить выбранное") != null }
        checkKept()
        press("Удалить выбранное")
        press("Из списка и с устройства")
        press("Удалить", exact = true)
        until("device") { queue.items.value.isEmpty() && findText("Загрузок пока нет") != null }
    }
}
