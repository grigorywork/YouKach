package ru.youkach.app

import android.animation.ValueAnimator
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** An isolated emulator, no network. Run with animator_duration_scale at both 0 and 1. */
class MotionProbe : Instrumentation() {
    private val result = Bundle()

    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        try {
            val app = targetContext.applicationContext as TestApp
            TransferDatabase(targetContext).use { db ->
                check(app.folders.current.name == "YouKachQA" && db.load().isEmpty())
                val records = List(2_112) { i ->
                    Transfer(Links.WATCH + "abcdefghijk", "Ролик № $i", "auto", 720, "mp4", 100,
                        stage = Stage.CANCELED)
                }
                result.putInt("rows", records.size)
                db.write(records.asReversed())
                try {
                    exercise()
                } finally {
                    db.write(records, delete = true)
                }
                check(db.load().isEmpty())
            }
            result.putString("check", "PASS")
        } catch (e: Exception) {
            result.putString("check", "FAIL")
            result.putString("error", e.javaClass.simpleName)
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "MotionProbe.kt" }.toString())
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    private fun until(phase: String, condition: () -> Boolean) {
        result.putString("phase", phase)
        val deadline = SystemClock.elapsedRealtime() + 100_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(300)
        }
    }

    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isVisibleToUser && (node.text?.toString() == label ||
                node.contentDescription?.toString() == label)) return node
        for (i in 0 until node.childCount) find(node.getChild(i), label)?.let { return it }
        return null
    }

    private fun node(label: String) = find(uiAutomation.rootInActiveWindow, label)

    private fun click(label: String) {
        var current = checkNotNull(node(label))
        while (!current.isClickable) current = checkNotNull(current.parent)
        check(current.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun firstRow(): Pair<Int, Int>? {
        val root = uiAutomation.rootInActiveWindow ?: return null
        for (i in 0 until 24) {
            val item = find(root, "Ролик № $i") ?: continue
            val rect = Rect()
            item.getBoundsInScreen(rect)
            if (!rect.isEmpty) return i to rect.top
        }
        return null
    }

    // Accessibility may still be showing the previous Compose tree during navigation.
    // Wait for the settled screen before reading either side of the scroll comparison.
    private fun settle() {
        waitForIdleSync()
        uiAutomation.waitForIdle(350, 8_000)
        uiAutomation.serviceInfo = uiAutomation.serviceInfo
    }

    private fun exercise() {
        val home = startActivitySync(Intent(targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val model = ViewModelProvider(home)[ScreenModel::class.java]
        val frames = AtomicInteger()
        val draw = ViewTreeObserver.OnDrawListener { frames.incrementAndGet() }
        val view = home.window.decorView
        try {
            until("home") { home.hasWindowFocus() && node("Загрузки") != null }
            runOnMainSync {
                view.viewTreeObserver.addOnDrawListener(draw)
                result.putString("enabled", ValueAnimator.areAnimatorsEnabled().toString())
                model.edit("черновик")
            }
            until("draft") { node("черновик") != null }
            click("Загрузки")
            until("library") { node("Ролик № 0") != null && node("черновик") == null }
            SystemClock.sleep(600)
            var list = checkNotNull(node("Ролик № 0"))
            while (!list.isScrollable) list = checkNotNull(list.parent)
            check(list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
            until("scrolled") { (firstRow()?.first ?: 0) > 0 }
            settle()
            val anchor = checkNotNull(firstRow())
            check(anchor.first > 0)
            result.putString("anchor", anchor.toString())
            click("Настройки")
            until("settings") { node("Тема") != null && firstRow() == null }
            settle()
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            until("backToList") { model.route == Route.DOWNLOADS && node("К ссылке") != null }
            settle()
            until("restore") {
                val restored = firstRow()
                result.putString("restored", restored.toString())
                restored == anchor
            }
            result.putString("restoredRow", anchor.first.toString())
            // One target per frame, faster than the transition. End on a known screen.
            val done = CountDownLatch(1)
            val path = listOf(Route.HOME, Route.DOWNLOADS, Route.DOWNLOAD_SETTINGS, Route.DOWNLOADS)
            fun next(index: Int) {
                if (index == 12) {
                    done.countDown()
                    return
                }
                view.postOnAnimation {
                    model.route = path[index % path.size]
                    next(index + 1)
                }
            }
            result.putString("phase", "interrupt")
            runOnMainSync { next(0) }
            check(done.await(90, TimeUnit.SECONDS))
            // The final postOnAnimation updates the model before Compose publishes the new
            // accessibility nodes. A cached row can briefly look valid from the previous route.
            result.putString("phase", "settle")
            settle()
            until("lastTarget") {
                model.route == Route.DOWNLOADS && firstRow() == anchor && node("Тема") == null &&
                    node("К ссылке")?.let { it.refresh() && it.isEnabled } == true
            }
            click("К ссылке")
            until("toLink") { model.route == Route.HOME && node("черновик") != null && firstRow() == null }
            click("Настройки")
            until("homeSettings") { node("Назад") != null && node("Тема") != null }
            click("Назад")
            until("homeAgain") { model.route == Route.HOME && node("черновик") != null }
            result.putString("draws", frames.get().toString())
            check(frames.get() > 0 && !Engine.ready)
            result.putString("reversals", "12")
            result.putString("draft", "PASS")
        } finally {
            runOnMainSync {
                if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnDrawListener(draw)
                home.finish()
            }
        }
    }
}
