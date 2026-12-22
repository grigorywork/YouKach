package ru.youkach.app

import android.app.Instrumentation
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
        try {
            TransferDatabase(targetContext).use { db ->
                val app = targetContext.applicationContext as YouKach
                check(app.folders.current.name == "YouKachQA" && db.load().isEmpty())
                val file = File.createTempFile("test", ".mp4", app.cacheDir)
                try {
                    file.writeBytes(app.assets.open("check.mp4").use { it.readBytes() })
                    val task = Transfer(Links.WATCH+"abcdefghijk", "Тестовый ролик", "18", 180, "mp4",
                        file.length(), stage = Stage.FINISHED)
                    val uri = saveVideo(app, file, task).first
                    try {
                        db.write(listOf(task.copy(uri=uri.toString())),false)
                        exercise(app.queue)
                        check(!Engine.ready)
                        result.putString("engineIdle", "PASS")
                    } finally {
                        db.write(listOf(task),true)
                        check(app.contentResolver.delete(uri,null,null) == 1)
                    }
                } finally { file.delete() }
            }
            result.putString("check","PASS")
        } catch (e: Exception) {
            result.putString("check", "FAILED " + e.javaClass.simpleName)
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "LibraryProbe.kt" }.toString())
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

    private fun findText(label: String, node: AccessibilityNodeInfo? = uiAutomation.rootInActiveWindow): Rect? {
        node ?: return null
        if (node.isVisibleToUser && node.text?.contains(label) == true) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (!rect.isEmpty) return rect
        }
        for (index in 0 until node.childCount) findText(label, node.getChild(index))?.let { return it }
        return null
    }

    private fun tap(bounds: Rect) {
        val start = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { sendPointerSync(event) } finally { event.recycle() }
            SystemClock.sleep(80)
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

    private fun exercise(queue: TransferQueue) {
        val home = startActivitySync(Intent(targetContext,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("downloads",true))
        val monitor=addMonitor(PlayerActivity::class.java.name,null,false)
        try {
            until("button") { home.hasWindowFocus() && findText("Открыть видео")!=null }
            val item = queue.items.value.single()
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
            until("ready") { findText("Открыть видео") != null }
            capture("downloads")
            tap(checkNotNull(findText("Открыть видео")))
            val screen = checkNotNull(waitForMonitorWithTimeout(monitor,120_000)) as PlayerActivity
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
        } finally {
            removeMonitor(monitor)
            runOnMainSync { home.finish() }
        }
    }
}
