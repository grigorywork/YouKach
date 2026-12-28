package ru.youkach.app

import android.content.Context
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns

internal data class RemovalResult(val ids: Set<String>, val failed: Int)

/** Only confirmed, successfully deleted documents can leave the history. */
internal fun removeSelectedFiles(
    selected: List<Transfer>, delete: (Transfer) -> Boolean
): RemovalResult {
    val removedIds = mutableSetOf<String>()
    val deleted = mutableSetOf<String>()
    var failures = 0
    for (task in selected) {
        if (task.reserved) continue
        if (task.stage != Stage.FINISHED) {
            removedIds.add(task.id)
            continue
        }
        val success = try {
            task.uri.isNotBlank() && (task.uri in deleted || delete(task))
        } catch (_: Exception) {
            false
        }
        if (success) {
            deleted.add(task.uri)
            removedIds.add(task.id)
        } else failures++
    }
    return RemovalResult(removedIds, failures)
}

/** Accept known aliases only for the corresponding audio format. */
internal fun Transfer.matchesSavedType(type: String?): Boolean = when {
    isMp3 -> type == MP3_MIME || type == "audio/mp3"
    isAudio -> type == M4A_MIME || type == "audio/m4a" || type == "audio/x-m4a"
    else -> type?.startsWith("video/") == true
}

// Android 11's ExternalStorageProvider can report audio/mpeg for an M4A document.
// Resolve that specific conflict using both the real filename and an audio-only AAC track.
internal fun Transfer.matchesSavedDocument(context: Context, uri: Uri): Boolean {
    val resolver = context.contentResolver
    val type = resolver.getType(uri)
    if (matchesSavedType(type)) return true
    if (type != MP3_MIME || ext != "m4a" || uri.authority !in setOf(
            "com.android.externalstorage.documents", context.packageName + ".files", MediaStore.AUTHORITY))
        return false
    val namedM4a = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        it.count == 1 && it.moveToFirst() && it.getString(0)?.endsWith(".m4a", ignoreCase = true) == true
    } ?: false
    if (!namedM4a) return false
    val media = MediaExtractor()
    return try {
        media.setDataSource(context, uri, null)
        media.trackCount == 1 && media.getTrackFormat(0).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
    } finally { media.release() }
}

/** Called only after a separate device deletion confirmation, on the IO dispatcher. */
internal fun deleteSavedVideo(context: Context, task: Transfer): Boolean {
    val uri = savedDocument(context.packageName, task) ?: return false
    if (uri.query != null || task.bytes <= 0) return false
    val resolver = context.contentResolver
    if (task.folder.isNotEmpty()) {
        checkFolder(context, task.folder)
        if (!DocumentsContract.isDocumentUri(context, uri)) return false
    }
    // Never delete a directory, a collection, or a replaced document of another size.
    if (!task.matchesSavedDocument(context, uri)) return false
    val media = uri.authority == MediaStore.AUTHORITY
    if (media && (Build.VERSION.SDK_INT < 29 || !ownsMedia(context, uri, task))) return false
    val matches = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
        it.count == 1 && it.moveToFirst() && !it.isNull(0) && it.getLong(0) == task.bytes
    } ?: false
    if (!matches) return false
    return if (task.folder.isNotEmpty()) DocumentsContract.deleteDocument(resolver, uri)
    else resolver.delete(uri, null, null) == 1
}

internal fun Transfer.matchesMediaFolder(downloads: String, relativePath: String?): Boolean {
    val folder = relativePath?.trimEnd('/') ?: return false
    return folder == mediaFolder(downloads, audio = false) || (isAudio && folder == mediaFolder(downloads, audio = true))
}

@androidx.annotation.RequiresApi(29)
private fun ownsMedia(context: Context, uri: Uri, task: Transfer): Boolean {
    val columns = arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.RELATIVE_PATH)
    return context.contentResolver.query(uri, columns, null, null, null)?.use {
        it.count == 1 && it.moveToFirst() && it.getString(0) == context.packageName &&
            task.matchesMediaFolder(Environment.DIRECTORY_DOWNLOADS, it.getString(1))
    } ?: false
}
