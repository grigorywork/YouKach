package ru.youkach.app

import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider

/** On an isolated test emulator only. No account or VK application is involved. */
class InputProbe : Instrumentation() {
    private val result = Bundle()
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        try {
            exercise()
            result.putString("check", "PASS")
        } catch (e: Exception) {
            result.putString("check", "FAILED " + e.javaClass.simpleName)
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "InputProbe.kt" }.toString())
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    private fun until(label: String, wait: Long = 45_000, match: () -> Boolean) {
        result.putString("phase", label)
        val deadline = SystemClock.elapsedRealtime() + wait
        while (!match()) {
            check(SystemClock.elapsedRealtime() < deadline) { label }
            SystemClock.sleep(400)
        }
    }

    private fun editor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) editor(node.getChild(i))?.let { return it }
        return null
    }

    private fun tap(bounds: Rect) {
        val start = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            sendPointerSync(event)
            event.recycle()
            SystemClock.sleep(80)
        }
    }

    private fun exercise() {
        val home = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val testLink = "https://vkvideo.ru/video-123_456"
        val uriLink = "https://vk.com/clip-777_111"
        val model = ViewModelProvider(home as MainActivity)[ScreenModel::class.java]
        val clip = home.getSystemService(ClipboardManager::class.java)
        until("home", 100_000) { home.hasWindowFocus() && editor(uiAutomation.rootInActiveWindow) != null }
        val original = clip.primaryClip
        try {
            runOnMainSync { clip.setPrimaryClip(ClipData.newPlainText("sample", "Видео «$testLink»")) }
            check(model.input.isEmpty())
            val rect = Rect()
            checkNotNull(editor(uiAutomation.rootInActiveWindow)).getBoundsInScreen(rect)
            check(!rect.isEmpty)
            tap(rect)
            until("firstTap") { model.input == testLink }
            SystemClock.sleep(3000)
            until("focus") { editor(uiAutomation.rootInActiveWindow)?.isFocused == true }
            check(!model.loading && model.video == null)
            result.putString("firstTap", "PASS")
            runOnMainSync {
                clip.setPrimaryClip(ClipData.newRawUri("sample", uriLink.toUri()))
                check(home.clipboardLink()?.original == uriLink)
            }
            result.putString("uri", "PASS")
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            SystemClock.sleep(2000)
            check(model.input == testLink)
            val monitor = addMonitor(ShareActivity::class.java.name, null, false)
            result.putString("phase", "send")
            runOnMainSync {
                home.startActivity(Intent(home, ShareActivity::class.java).apply {
                    action = Intent.ACTION_SEND
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Ролик")
                    clipData = ClipData.newPlainText("url", uriLink)
                })
            }
            val target = checkNotNull(waitForMonitorWithTimeout(monitor, 100_000)) as ShareActivity
            until("share") { target.hasWindowFocus() && editor(uiAutomation.rootInActiveWindow) != null }
            check(target.taskId != home.taskId)
            val received = ViewModelProvider(target)[ScreenModel::class.java]
            check(received.input == uriLink && !received.loading && received.problem == null && received.video == null)
            check(target.intent.clipData == null && !target.intent.hasExtra(Intent.EXTRA_TEXT))
            val other = "https://youtu.be/abcdefghijk"
            runOnMainSync {
                target.startActivity(Intent(target, ShareActivity::class.java).apply {
                    action = Intent.ACTION_SEND
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Пример $other")
                })
            }
            until("newIntent") { received.input == other }
            SystemClock.sleep(1200)
            check(!received.loading && received.problem == null && received.video == null)
            check(target.intent.clipData == null && !target.intent.hasExtra(Intent.EXTRA_TEXT))
            check(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                clipData = ClipData.newRawUri("test", "content://example.test/data?source=$other".toUri())
            }.sharedLink() == null)
            result.putString("manualCheck", "PASS")
            result.putString("separateTask", "PASS")
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            until("return") { home.hasWindowFocus() }
            check(model.input == testLink)
            result.putString("back", "PASS")
            check(!Engine.ready)
            result.putString("engineIdle", "PASS")
        } finally {
            runOnMainSync {
                if (original != null) clip.setPrimaryClip(original)
                else clip.setPrimaryClip(ClipData.newPlainText("empty", ""))
                home.finish()
            }
        }
    }
}
