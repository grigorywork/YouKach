package ru.youkach.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

private val mime = mapOf(
    "mp4" to "video/mp4", "webm" to "video/webm",
    "mkv" to "video/x-matroska", "mov" to "video/quicktime"
)

internal fun checkCapacity(context: Context, dir: File, bytes: Long) {
    if (bytes <= 0) return
    val space = dir.usableSpace
    if (bytes <= space / 2) return
    // Ask about reclaimable space only on the low-space path. No speculative allocation.
    val manager = context.getSystemService(StorageManager::class.java)
    val allocatable = try {
        manager.getAllocatableBytes(manager.getUuidForPath(dir))
    } catch (_: IOException) {
        space
    } catch (_: SecurityException) {
        space
    }
    if (bytes > maxOf(space, allocatable) / 2) {
        throw UserProblem("Недостаточно памяти для видео и временного файла.")
    }
}

fun saveVideo(c: Context, file: File, task: Transfer): Pair<Uri, Long> {
    val name = cleanName(task.title)
    val type = mime.getValue(task.ext)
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

private val publicationLock = Any()

@RequiresApi(29)
private fun saveToDownloads(c: Context, file: File, length: Long, name: String, type: String): Uri {
    val resolver = c.contentResolver
    val content = ContentValues().apply {
        // Some Android 11 providers return the same pending row on simultaneous
        // inserts with identical display names. Never open that row for a second writer.
        put(MediaStore.MediaColumns.DISPLAY_NAME, "YouKach-${UUID.randomUUID()}.${file.extension}")
        put(MediaStore.MediaColumns.MIME_TYPE, type)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/YouKach")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val destination = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, content))
    return writePending(file, length,
        open = { checkNotNull(resolver.openOutputStream(destination)) },
        rollback = { resolver.delete(destination, null, null) }
    ) {
        content.clear()
        content.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        content.put(MediaStore.MediaColumns.IS_PENDING, 0)
        // The large writes run concurrently. Only the final name assignment is serialized.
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
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "YouKach")
    check(dir.mkdirs() || dir.isDirectory)
    val temp = File.createTempFile(".youkach", ".part", dir)
    val target = writePending(file, length, temp::outputStream, { temp.delete() }) {
        publishLegacy(temp, dir, name, ext)
    }
    val uri = FileProvider.getUriForFile(c, "${c.packageName}.files", target)
    runCatching { MediaScannerConnection.scanFile(c, arrayOf(target.absolutePath), arrayOf(type), null) }
    return uri
}

fun openVideo(context: Context, t: Transfer, share: Boolean) {
    try {
        val uri = t.uri.toUri()
        require(uri.scheme == "content")
        val intent = if (share) Intent(Intent.ACTION_SEND).setType(mime[t.ext]).putExtra(Intent.EXTRA_STREAM, uri)
            else Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime[t.ext])
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(if (share) Intent.createChooser(intent,"Поделиться видео") else intent)
    } catch (_: Exception) {
        Toast.makeText(context,"Не удалось открыть файл. Проверьте папку сохранения и наличие плеера.",Toast.LENGTH_LONG).show()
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
