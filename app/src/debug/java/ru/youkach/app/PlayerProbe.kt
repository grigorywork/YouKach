package ru.youkach.app

import android.app.Instrumentation
import android.content.Intent
import android.provider.DocumentsContract
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.util.UUID

/** Verify the real decoder, both output providers and the intent boundary on the lab emulator. */
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerProbe : Instrumentation() {
    private val result = Bundle()
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val app = targetContext.applicationContext as YouKach
        val folder = app.folders.current
        try {
            check(folder.name == "YouKachQA" && Build.HARDWARE in setOf("ranchu", "goldfish"))
            checkDocumentBoundary(app)
            for (ext in listOf("mp4", "m4a", "mp3")) {
                val file = File.createTempFile("player-check", ".$ext", app.cacheDir)
                try {
                    app.assets.open("check.$ext").use { input -> file.outputStream().use { input.copyTo(it) } }
                    for (tree in listOf("", folder.tree).distinct()) verify(app, file, tree)
                } finally {
                    file.delete()
                }
            }
            result.putString("check","PASS")
        } catch (e: Exception) {
            result.putString("check", "FAILED " + e.javaClass.simpleName)
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "PlayerProbe.kt" }.toString())
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    // Synthetic URIs only. No provider is called for these cases.
    private fun checkDocumentBoundary(app: YouKach) {
        result.putString("phase", "documentBoundary")
        val tree = DocumentsContract.buildTreeDocumentUri("example.documents", "disk:folder/one")
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, "audio/subdirectory")
        val file = DocumentsContract.buildDocumentUriUsingTree(tree, "opaque:folder/item.mp4")
        val saved = Transfer(Links.WATCH + "abcdefghijk", "QA", "18", 180, "mp4", 10L,
            stage = Stage.FINISHED, folder = tree.toString(), uri = file.toString())
        check(isTreeDocument(tree, file, parent))
        check(savedDocument(app.packageName, saved) == file)
        check(!isTreeDocument(tree, parent, parent))
        for (invalid in listOf(
            root, tree, file.buildUpon().authority("other.documents").build(),
            file.buildUpon().appendQueryParameter("mode", "other").build(),
            file.buildUpon().fragment("other").build(),
            DocumentsContract.buildDocumentUriUsingTree(
                DocumentsContract.buildTreeDocumentUri("example.documents", "other"), "opaque:folder/item.mp4")
        )) {
            check(!isTreeDocument(tree, invalid, parent))
            check(savedDocument(app.packageName, saved.copy(uri = invalid.toString())) == null)
        }
        check(savedDocument(app.packageName, saved.copy(folder = "$tree?extra=1")) == null)
        check(savedDocument(app.packageName, saved.copy(folder = root.toString())) == null)
        val legacy = saved.copy(folder = "", uri = "content://${app.packageName}.files/videos/QA.mp4")
        check(savedDocument(app.packageName, legacy)?.toString() == legacy.uri)
        result.putString("documentBoundary", "PASS")
    }

    private fun verify(app: YouKach, file: File, tree: String) {
        val ext = file.extension
        val task = Transfer(Links.WATCH+"abcdefghijk", "Тест плеера " + UUID.randomUUID(),
            "18", 180, ext, file.length(), stage = Stage.FINISHED, folder = tree)
        val suffix = if (task.isAudio) ext else ""
        result.putString("phase", "save")
        val uri = saveVideo(app, file, task).first
        val saved = task.copy(uri = uri.toString())
        var removed = false
        try {
            result.putString("phase", "permissions")
            check(savedDocument(app.packageName, saved) == uri)
            check(savedDocument(app.packageName, saved.copy(stage=Stage.WAIT)) == null)
            check(savedDocument(app.packageName, saved.copy(uri="content://elsewhere/file/1")) == null)
            check(savedDocument(app.packageName, saved.copy(uri=tree)) == null)
            check(savedDocument(app.packageName, saved.copy(uri="https://example.test/clip.mp4")) == null)
            val launch = playbackIntent(app, uri, saved)
            check(launch.component?.className == PlayerActivity::class.java.name && launch.flags == 0)
            check(launch.data == null && launch.clipData == null && launch.getStringExtra(PlayerActivity.EXTRA_DOCUMENT) == uri.toString())
            for (share in listOf(false, true)) {
                val intent = readIntent(uri, task.mediaMime, share)
                check(intent.flags == Intent.FLAG_GRANT_READ_URI_PERMISSION)
                check(intent.clipData?.itemCount == 1 && intent.clipData?.getItemAt(0)?.uri == uri)
            }
            val label = (if (tree.isEmpty()) "mediaStore" else "folder") + suffix
            result.putString("phase", label)
            exercise(launch, false)
            result.putString(label, "PASS")
            result.putString("phase", "delete-" + label)
            check(!deleteSavedVideo(app, saved.copy(bytes = saved.bytes + 1)))
            removed = deleteSavedVideo(app, saved)
            check(removed)
            result.putString(label + "Delete", "PASS")
        } finally {
            if (!removed) {
                if (tree.isEmpty()) app.contentResolver.delete(uri, null, null)
                else DocumentsContract.deleteDocument(app.contentResolver, uri)
            }
        }
        if (tree.isEmpty() && !task.isAudio) {
            result.putString("phase", "removed")
            exercise(playbackIntent(app, uri, saved), true)
            result.putString("removed", "PASS")
        }
    }

    private fun exercise(intent: Intent, missing: Boolean) {
        val screen = startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as PlayerActivity
        try {
            val end = SystemClock.elapsedRealtime() + 100_000
            var ready = false
            while (!ready) {
                var error = false
                runOnMainSync {
                    error = screen.problem != null
                    val counters = if (intent.type?.startsWith("audio/") == true) {
                        check(screen.player?.videoDecoderCounters == null)
                        screen.player?.audioDecoderCounters
                    } else screen.player?.videoDecoderCounters
                    val rendered = counters?.renderedOutputBufferCount ?: 0
                    if (!missing) {
                        val phase = result.getString("phase")
                        result.putInt("${phase}Frames", rendered)
                        result.putInt("${phase}State", screen.player?.playbackState ?: -1)
                    }
                    ready = if (missing) error else rendered > 0 && screen.hasWindowFocus()
                }
                check(missing || !error)
                check(SystemClock.elapsedRealtime() < end)
                SystemClock.sleep(350)
            }
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            while (!screen.isDestroyed) {
                SystemClock.sleep(350)
                check(SystemClock.elapsedRealtime() < end + 10_000)
            }
            runOnMainSync { check(screen.player == null) }
        } finally {
            runOnMainSync { if (!screen.isDestroyed) screen.finish() }
        }
    }
}
