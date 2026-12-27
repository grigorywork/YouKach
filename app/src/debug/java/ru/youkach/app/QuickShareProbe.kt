package ru.youkach.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityWindowInfo
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Exercise the real service and storage on an empty debug emulator. Never dispatch the chooser. */
class QuickShareProbe : Instrumentation() {
    private val result = Bundle()
    private var scenario = "foreground"
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        scenario = arguments?.getString("scenario") ?: scenario
        result.putString("scenario", scenario)
        start()
    }

    override fun onStart() {
        try {
            check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
            runBlocking { withTimeout(240_000) { exercise(targetContext.applicationContext as TestApp) } }
            result.putString("check", "PASS")
        } catch (e: Exception) {
            result.putString("check", "FAILED " + e.javaClass.simpleName)
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "QuickShareProbe.kt" }.toString())
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    private suspend fun exercise(app: TestApp) = TransferDatabase(app).use { db ->
        val queue = app.queue
        check(app.folders.current.name == "YouKachQA" && db.load().isEmpty() && queue.items.value.isEmpty())
        val prefs = app.getSharedPreferences("options", Context.MODE_PRIVATE)
        val key = "quick_share_auto"
        val original = prefs.all[key] as? Boolean
        val bytes = app.assets.open("check.mp4").use { it.readBytes() }
        val url = Links.WATCH + "abcdefghijk"
        val notices = app.getSystemService(NotificationManager::class.java)
        notices.cancelAll()
        val background = scenario == "closed"
        val inspectBanner = scenario == "headsUp"
        val prompt = scenario == "allow"
        if (prompt) {
            check(Build.VERSION.SDK_INT == 33 && app.packageName == "ru.youkach.app.debug")
            prefs.edit(commit = true) { remove(NOTIFICATION_PROMPT) }
        }
        if (inspectBanner || prompt) {
            val info = uiAutomation.serviceInfo
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            uiAutomation.serviceInfo = info
            if (Build.VERSION.SDK_INT >= 33) uiAutomation.setCacheEnabled(false)
        }
        val fetched = CompletableDeferred<Unit>()
        val publish = CompletableDeferred<Unit>()
        val downloads = AtomicInteger()
        val requests = AtomicInteger()
        val launches = CopyOnWriteArrayList<Intent>()
        val monitor = object : ActivityMonitor() {
            override fun onStartActivity(intent: Intent): ActivityResult? {
                if (intent.component?.className == QuickShareActivity::class.java.name) return null
                if (intent.action == "android.content.pm.action.REQUEST_PERMISSIONS") {
                    requests.incrementAndGet()
                    return null
                }
                launches.add(intent)
                return ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        var screen: Activity? = null
        addMonitor(monitor)
        try {
            prefs.edit { putBoolean(key, true) }
            app.testFetch = { task, dir, report ->
                check(downloads.incrementAndGet() == 1 && task.url == url && task.selector == "auto")
                report(DownloadProgress(1200L, bytes.size.toLong()))
                fetched.complete(Unit)
                publish.await()
                withContext(Dispatchers.IO) { File(dir, "clip.mp4").apply { writeBytes(bytes) } }
            }
            result.putString("phase", "receive")
            screen = startActivitySync(Intent(app, QuickShareActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "Ролик https://youtu.be/abcdefghijk")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            if (prompt) {
                result.putString("phase", "permission")
                withTimeout(25_000) {
                    while (!allowNotifications()) delay(100)
                }
                result.putBoolean("systemPermission", true)
            }
            result.putString("phase", "download")
            withTimeout(60_000) { fetched.await() }
            waitForIdleSync()
            if (inspectBanner) {
                val visible = withTimeoutOrNull(4500) {
                    while (!systemBanner()) delay(100)
                    true
                } ?: false
                result.putBoolean("systemBanner", visible)
            }
            delay(350)
            val active = notices.activeNotifications.toList()
            result.putString("posted", active.joinToString(",") {
                "${it.id}/${it.notification.channelId}/${it.notification.flags}"
            })
            val high = active.filter {
                it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0 &&
                    notices.getNotificationChannel(it.notification.channelId)?.importance == NotificationManager.IMPORTANCE_HIGH
            }
            result.putInt("startAlerts", high.size)
            result.putBoolean("asked", prefs.getBoolean(NOTIFICATION_PROMPT, false))
            if (scenario.startsWith("denied")) {
                result.putBoolean("settingsHint", withTimeoutOrNull(5_000) {
                    while (!hasLabel(uiAutomation.rootInActiveWindow, "Настроить уведомления")) delay(100)
                    true
                } ?: false)
            }
            if (high.isNotEmpty()) {
                val start = high.single()
                check(start.tag == queue.items.value.single().id)
                check(start.notification.visibility == android.app.Notification.VISIBILITY_PRIVATE)
                check(start.notification.flags and android.app.Notification.FLAG_ONLY_ALERT_ONCE != 0)
                check(start.notification.timeoutAfter in 1_000L..10_000L)
                check(start.notification.contentIntent != null)
                if (Build.VERSION.SDK_INT >= 31) check(start.notification.contentIntent.isImmutable)
                result.putString("privateOneShot", "PASS")
            }
            result.putInt("startNotices", active.size)
            result.putInt("progressImportance", notices.getNotificationChannel("video")?.importance ?: -1)
            if (background) {
                val activity = checkNotNull(screen)
                withContext(Dispatchers.Main) { activity.finish() }
                withTimeout(15_000) { while (!activity.isDestroyed) delay(50) }
            }
            publish.complete(Unit)
            val task = queue.items.first { it.isNotEmpty() && it.none(Transfer::active) }.single()
            check(task.url == url && task.bytes == bytes.size.toLong())
            val uri = checkNotNull(savedDocument(app.packageName, task))
            check(app.contentResolver.openInputStream(uri)!!.use { it.readBytes().contentEquals(bytes) })
            result.putString("phase", "chooser")
            if (!background) withTimeout(30_000) { while (launches.isEmpty()) delay(100) }
            delay(1500)
            waitForIdleSync()
            check(downloads.get() == 1 && queue.items.value.single() == task)
            if (background) check(launches.isEmpty()) else verifyChooser(launches.single(), uri)
            val ready = notices.activeNotifications.firstOrNull { it.id == 2 && !it.isOngoing }?.notification
            val importance = ready?.let { notices.getNotificationChannel(it.channelId)?.importance }
            result.putBoolean("enabled", notices.areNotificationsEnabled())
            result.putInt("permissionPrompts", requests.get())
            result.putInt("importance", importance ?: -1)
            result.putInt("noticeActions", ready?.actions?.size ?: 0)
            result.putBoolean("notice", ready != null)
            result.putInt("downloads", downloads.get())
            result.putInt("choosers", launches.size)
            if (!background) result.putString("readOnlyFile", "PASS")
        } finally {
            withContext(NonCancellable) {
                withContext(Dispatchers.Main) {
                    screen?.finish()
                    queue.items.value.filter { it.url == url }.forEach(queue::cancel)
                }
                publish.complete(Unit)
                notices.cancelAll()
                removeMonitor(monitor)
                app.testFetch = null
                prefs.edit(commit = true) { if (original == null) remove(key) else putBoolean(key, original) }
                withTimeout(60_000) {
                    val ids = queue.items.first { rows -> rows.none { it.url == url && it.active } }
                        .filter { it.url == url }.mapTo(hashSetOf()) { it.id }
                    withContext(Dispatchers.Main) { queue.removeHistory(ids, includeFiles = true) }
                    while (queue.items.value.any { it.id in ids } || db.load().any { it.id in ids }) delay(150)
                }
            }
        }
    }

    // Only the Android 13 test image's permission dialog on this disposable debug AVD.
    private fun allowNotifications(): Boolean {
        val root = uiAutomation.rootInActiveWindow ?: return false
        if (root.packageName?.toString() !in setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")) return false
        val button = root.findAccessibilityNodeInfosByViewId("com.android.permissioncontroller:id/permission_allow_button")
            .firstOrNull { it.isVisibleToUser && it.isEnabled } ?: return false
        return button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun hasLabel(node: AccessibilityNodeInfo?, text: String): Boolean {
        if (node == null) return false
        if (node.isVisibleToUser && (node.text?.toString() == text || node.contentDescription?.toString() == text)) return true
        for (i in 0 until node.childCount) if (hasLabel(node.getChild(i), text)) return true
        return false
    }

    // Observe the actual SystemUI window without expanding the notification shade. Never log other text.
    private fun systemBanner(): Boolean = uiAutomation.windows.any { window ->
        if (window.type != AccessibilityWindowInfo.TYPE_SYSTEM) return@any false
        val root = window.root ?: return@any false
        root.packageName?.toString() == "com.android.systemui" &&
            hasLabel(root, "Видео добавлено в загрузки")
    }

    private fun verifyChooser(chooser: Intent, uri: Uri) {
        check(chooser.action == Intent.ACTION_CHOOSER)
        val send = checkNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
        check(send.action == Intent.ACTION_SEND && send.type == "video/mp4")
        check(send.component == null && send.`package` == null && send.data == null)
        check(send.extras?.keySet() == setOf(Intent.EXTRA_STREAM))
        check(IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java) == uri)
        val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        for (intent in listOf(chooser, send)) {
            check(intent.flags and grants == Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val clip = checkNotNull(intent.clipData)
            check(clip.itemCount == 1 && clip.getItemAt(0).uri == uri)
        }
    }
}
