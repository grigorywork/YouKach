package ru.youkach.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal const val DEFAULT_FOLDER = "Загрузки / YouKach"
internal const val AUDIO_DIRECTORY = "Аудио"
private const val AUDIO_UNAVAILABLE = "Не удалось открыть подпапку «Аудио». Проверьте её название и доступ на запись."
private const val FOLDER_UNAVAILABLE = "Нет доступа к папке. Выберите папку в настройках и повторите загрузку."
private const val GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

internal data class Folder(val tree: String = "", val name: String = DEFAULT_FOLDER)

internal class DownloadFolders(private val context: Context) {
    private val prefs = context.getSharedPreferences("download_location", Context.MODE_PRIVATE)
    var current by mutableStateOf(Folder(
        prefs.getString("tree", null).orEmpty(), prefs.getString("name", null) ?: DEFAULT_FOLDER
    ))
        private set
    var selecting by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private fun save(folder: Folder) {
        prefs.edit { putString("tree", folder.tree); putString("name", folder.name) }
        current = folder
        error = null
    }

    // Existing tasks and saved files may still rely on a previously granted tree.
    fun reset() = save(Folder())

    suspend fun select(uri: Uri) {
        if (selecting) return
        selecting = true
        try {
            val folder = withContext(Dispatchers.IO) {
                val resolver = context.contentResolver
                require(uri.scheme == "content" && DocumentsContract.isTreeUri(uri))
                val root = documentRoot(uri)
                val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
                val name = resolver.query(root, columns, null, null, null)?.use { cursor ->
                    check(cursor.moveToFirst() && cursor.getString(1) == Document.MIME_TYPE_DIR)
                    check(cursor.getInt(2) and Document.FLAG_DIR_SUPPORTS_CREATE != 0)
                    cursor.getString(0)?.take(100)?.takeIf(String::isNotBlank)
                } ?: error("No directory")
                resolver.takePersistableUriPermission(uri, GRANT)
                Folder(uri.toString(), name)
            }
            save(folder)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Не удалось получить доступ для записи. Выберите другую папку."
        } finally {
            selecting = false
        }
    }
}

private fun documentRoot(tree: Uri): Uri =
    DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

internal fun checkFolder(context: Context, tree: String) {
    if (tree.isEmpty()) return
    val allowed = context.contentResolver.persistedUriPermissions.any {
        it.isReadPermission && it.isWritePermission && it.uri.toString() == tree
    }
    if (!allowed) throw UserProblem(FOLDER_UNAVAILABLE)
}

// Android 11's DocumentsProvider picks a free name before creating the file.
// Concurrent calls for the same display name can otherwise pick the same path.
private val createDocumentLock = Any()

// Directory IDs are opaque and may contain slashes. Query children using the original tree
// grant, never append a path component to a document ID or request another grant.
private fun audioDirectory(resolver: ContentResolver, root: Uri): Uri {
    val parent = DocumentsContract.getDocumentId(root)
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(root, parent)
    val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
    var match: String? = null
    val rows = resolver.query(children, columns, null, null, null) ?: throw UserProblem(AUDIO_UNAVAILABLE)
    rows.use {
        // A cloud provider's incomplete listing cannot establish that the directory is absent.
        if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) throw UserProblem(AUDIO_UNAVAILABLE)
        while (it.moveToNext()) {
            if (it.getString(1) != AUDIO_DIRECTORY) continue
            val id = it.getString(0)
            if (match != null || id.isNullOrBlank() || id == parent ||
                it.getString(2) != Document.MIME_TYPE_DIR ||
                it.getInt(3) and Document.FLAG_DIR_SUPPORTS_CREATE == 0) throw UserProblem(AUDIO_UNAVAILABLE)
            match = id
        }
    }
    match?.let { return DocumentsContract.buildDocumentUriUsingTree(root, it) }
    val created = DocumentsContract.createDocument(resolver, root, Document.MIME_TYPE_DIR, AUDIO_DIRECTORY)
        ?: throw UserProblem(AUDIO_UNAVAILABLE)
    // Providers may silently rename on a name collision. Do not write to a different folder.
    val id = DocumentsContract.getDocumentId(created)
    if (id.isNullOrBlank() || id == parent || created != DocumentsContract.buildDocumentUriUsingTree(root, id)) {
        throw UserProblem(AUDIO_UNAVAILABLE)
    }
    val exact = resolver.query(created, columns, null, null, null)?.use {
        it.moveToFirst() && it.getString(1) == AUDIO_DIRECTORY && it.getString(2) == Document.MIME_TYPE_DIR
    }
    if (exact != true) throw UserProblem(AUDIO_UNAVAILABLE)
    return created
}

internal fun saveInTree(
    context: Context, tree: String, source: File, length: Long, name: String, mime: String
): Uri {
    val resolver = context.contentResolver
    try {
        checkFolder(context, tree)
        val root = documentRoot(tree.toUri())
        // Ask the provider for a fresh document. Never open an existing child by display name.
        val destination = synchronized(createDocumentLock) {
            val parent = if (isAudioMime(mime)) audioDirectory(resolver, root) else root
            DocumentsContract.createDocument(resolver, parent, mime, name)
        } ?: throw UserProblem(FOLDER_UNAVAILABLE)
        return writePending(source, length,
            open = { checkNotNull(resolver.openOutputStream(destination, "w")) },
            rollback = { DocumentsContract.deleteDocument(resolver, destination) }
        ) { destination }
    } catch (_: SecurityException) {
        throw UserProblem(FOLDER_UNAVAILABLE)
    } catch (_: java.io.FileNotFoundException) {
        throw UserProblem(FOLDER_UNAVAILABLE)
    }
}
