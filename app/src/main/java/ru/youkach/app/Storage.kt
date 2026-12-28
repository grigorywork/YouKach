package ru.youkach.app

import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.TreeSet

internal const val M4A_MIME = "audio/mp4"
internal const val MP3_MIME = "audio/mpeg"
internal fun isAudioMime(type: String?) = type == M4A_MIME || type == MP3_MIME
private val mime = mapOf(
    "mp4" to "video/mp4", "webm" to "video/webm",
    "mkv" to "video/x-matroska", "mov" to "video/quicktime",
    "m4a" to M4A_MIME, "mp3" to MP3_MIME
)

internal val Transfer.mediaMime: String get() = mime.getValue(ext)

internal fun mediaFolder(downloads: String, audio: Boolean) =
    if (audio) "$downloads/YouKach/$AUDIO_DIRECTORY" else "$downloads/YouKach"

internal fun legacyDirectory(downloads: File, audio: Boolean): File {
    fun child(parent: File, name: String) = File(parent, name).also {
        if (Files.isSymbolicLink(it.toPath()) || (!it.mkdirs() && !it.isDirectory)) {
            throw UserProblem("Не удалось создать папку «$name». Проверьте папку загрузки.")
        }
    }
    val root = child(downloads, "YouKach")
    return if (audio) child(root, AUDIO_DIRECTORY) else root
}

internal fun checkCapacity(context: Context, dir: File, bytes: Long, existing: Long = 0L) {
    if (bytes <= 0) return
    val space = dir.usableSpace
    // Allow room for the rest of the transfer and a complete copy during publication.
    val remaining = bytes - existing.coerceIn(0L, bytes)
    if (bytes <= space - remaining) return
    // Ask about reclaimable space only on the low-space path. No speculative allocation.
    val manager = context.getSystemService(StorageManager::class.java)
    val allocatable = try {
        manager.getAllocatableBytes(manager.getUuidForPath(dir))
    } catch (_: IOException) {
        space
    } catch (_: SecurityException) {
        space
    }
    if (bytes > maxOf(space, allocatable) - remaining) {
        throw UserProblem("Недостаточно памяти для загрузки и временного файла.")
    }
}

fun saveVideo(c: Context, file: File, task: Transfer): Pair<Uri, Long> {
    val name = cleanName(task.title)
    val type = task.mediaMime
    val length = file.length()
    require(file.isFile && length > 0) { "Empty media" }
    val uri = if (task.folder.isNotEmpty()) {
        saveInTree(c, task.folder, file, length, "$name.${task.ext}", type)
    } else if (Build.VERSION.SDK_INT >= 29) {
        saveToDownloads(c, file, length, "$name.${task.ext}", type)
    } else saveToLegacyFolder(c, file, length, name, task.ext, type)
    return uri to length
}

// Only expose a destination after its stream has closed successfully.
internal fun <T> writePending(
    file: File, length: Long, open: () -> OutputStream, rollback: () -> Unit, publish: () -> T
): T {
    try {
        open().use { output ->
            file.inputStream().use { input ->
                val copied = input.copyTo(output, 128 * 1024)
                if (copied == 0L || copied != length) throw IOException("Incomplete media")
            }
        }
        return publish()
    } catch (problem: Exception) {
        try {
            rollback()
        } catch (cleanup: Exception) {
            problem.addSuppressed(cleanup)
        }
        throw problem
    }
}

// Keep pending names distinct even before MediaStore has opened the first file.
// Completed files and collisions with other apps are handled by MediaStore.
internal class PendingNames {
    private val active = TreeSet(String.CASE_INSENSITIVE_ORDER)

    fun <T> use(name: String, write: (String) -> T): T {
        val reserved = synchronized(active) {
            var candidate = name
            var index = 0
            while (!active.add(candidate)) {
                candidate = "${name.substringBeforeLast('.')} (${++index}).${name.substringAfterLast('.')}"
            }
            candidate
        }
        try {
            return write(reserved)
        } finally {
            synchronized(active) { active.remove(reserved) }
        }
    }
}

private val pendingNames = PendingNames()
private val publicationLock = Any()

@RequiresApi(29)
private fun saveToDownloads(c: Context, file: File, length: Long, name: String, type: String): Uri =
    pendingNames.use(name) { displayName ->
        val resolver = c.contentResolver
        // The user-visible name is present from the start. Never publish a temporary UUID.
        val content = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, mediaFolder(Environment.DIRECTORY_DOWNLOADS, isAudioMime(type)))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val destination = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, content))
        writePending(file, length,
            open = { checkNotNull(resolver.openOutputStream(destination)) },
            rollback = { resolver.delete(destination, null, null) }
        ) {
            content.clear()
            content.put(MediaStore.MediaColumns.IS_PENDING, 0)
            // Do not serialize large copies. Only the final publish needs mutual exclusion.
            synchronized(publicationLock) {
                check(resolver.update(destination, content, null, null) == 1)
            }
            destination
        }
    }

@Suppress("DEPRECATION")
private fun saveToLegacyFolder(
    c: Context, file: File, length: Long, name: String, ext: String, type: String
): Uri {
    val dir = legacyDirectory(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        isAudioMime(type))
    val temp = File.createTempFile(".youkach", ".part", dir)
    val target = writePending(file, length, temp::outputStream, { temp.delete() }) {
        publishLegacy(temp, dir, name, ext)
    }
    val uri = FileProvider.getUriForFile(c, "${c.packageName}.files", target)
    runCatching { MediaScannerConnection.scanFile(c, arrayOf(target.absolutePath), arrayOf(type), null) }
    return uri
}

// The provider root is still named "videos" for compatibility with existing saved URIs.
internal fun Transfer.matchesLegacyPath(path: List<String>): Boolean {
    if (path.firstOrNull() != "videos") return false
    if (path.size != 2 && !(isAudio && path.size == 3 && path[1] == AUDIO_DIRECTORY)) return false
    val name = path.last()
    return '/' !in name && '\\' !in name && name.endsWith(".$ext")
}

// A task can point only to its own saved document. Never pass a tree or a write grant.
internal fun savedDocument(packageName: String, task: Transfer): Uri? {
    if (task.stage != Stage.FINISHED || task.ext !in mime) return null
    val uri = task.uri.toUri()
    if (uri.scheme != "content" || uri.authority.isNullOrBlank() ||
        uri.fragment != null || uri.userInfo != null || uri.port != -1) return null
    val path = uri.pathSegments
    val valid = when {
        task.folder.isNotEmpty() -> {
            val tree = task.folder.toUri()
            tree.scheme == "content" && tree.authority == uri.authority &&
                tree.pathSegments.size == 2 && DocumentsContract.isTreeUri(tree) &&
                path.size == 4 && path[0] == "tree" && path[1] == tree.lastPathSegment &&
                path[2] == "document" && path[3] != path[1] && path[3].isNotBlank()
        }
        uri.authority == MediaStore.AUTHORITY ->
            path.size == 3 && path[0] in setOf("external", "external_primary") && path[1] == "downloads" &&
                path[2].toLongOrNull()?.let { it > 0 } == true && uri.query == null
        uri.authority == "$packageName.files" -> uri.query == null && task.matchesLegacyPath(path)
        else -> false
    }
    return uri.takeIf { valid }
}

fun openVideo(context: Context, t: Transfer, share: Boolean) {
    val uri = savedDocument(context.packageName, t)
    if (uri == null) {
        Toast.makeText(context, "Файл недоступен. Проверьте папку загрузки.", Toast.LENGTH_LONG).show()
        return
    }
    if (share) {
        externalVideo(context, uri, t.mediaMime, true)
        return
    }
    val options = if (ValueAnimator.areAnimatorsEnabled()) {
        ActivityOptions.makeCustomAnimation(context, R.anim.player_enter, R.anim.player_underlay)
    } else ActivityOptions.makeCustomAnimation(context, 0, 0)
    context.startActivity(playbackIntent(context, uri, t), options.toBundle())
}

internal fun playbackIntent(context: Context, uri: Uri, t: Transfer): Intent {
    require(uri == savedDocument(context.packageName, t))
    return Intent(context, PlayerActivity::class.java)
        .setType(t.mediaMime).putExtra(PlayerActivity.EXTRA_DOCUMENT, uri.toString())
        .putExtra(Intent.EXTRA_TITLE, t.title)
}

internal fun readIntent(uri: Uri, type: String?, share: Boolean): Intent {
    require(uri.scheme == "content" && type in mime.values)
    return (if (share) Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
        else Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)).apply {
        clipData = ClipData.newRawUri(if (isAudioMime(type)) "Аудио" else "Видео", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal fun externalVideo(context: Context, uri: Uri, type: String?, share: Boolean) {
    try {
        val intent = readIntent(uri, type, share)
        val label = if (isAudioMime(type)) "Поделиться аудио" else "Поделиться видео"
        context.startActivity(if (share) Intent.createChooser(intent, label) else intent)
    } catch (_: Exception) {
        Toast.makeText(context, "Не удалось открыть файл. Проверьте папку и наличие плеера.", Toast.LENGTH_LONG).show()
    }
}

// Reserve the final name atomically even if two workers finish simultaneously.
internal fun publishLegacy(temp: File, dir: File, name: String, ext: String): File {
    require(ext in mime && name == cleanName(name) && temp.parentFile == dir)
    require(temp.isFile && temp.length() > 0)
    var target = File(dir, "$name.$ext")
    var index = 0
    while (!target.createNewFile()) {
        index++
        target = File(dir, "$name ($index).$ext")
    }
    if (!temp.renameTo(target)) {
        target.delete()
        throw IOException("Move failed")
    }
    return target
}
