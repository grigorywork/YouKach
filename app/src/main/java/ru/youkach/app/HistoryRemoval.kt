package ru.youkach.app

import android.content.Context
import android.net.Uri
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
    if (!task.matchesSavedType(resolver.getType(uri))) return false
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
