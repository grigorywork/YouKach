package ru.youkach.app

import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

internal fun ensurePrivateDirectory(dir: File) {
    check(Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS) || dir.mkdir())
}

/** Called under Engine.warm's lock once per process, before the library opens the executable. */
internal object YtDlpRuntime {
    private const val SIZE = 3_080_686L
    // Same signed resource checked by qa/verify_release.py.
    private val digest = "64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf"
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun verified(path: Path): Boolean {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) != SIZE) return false
        val sha = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                sha.update(buffer, 0, count)
            }
        }
        return MessageDigest.isEqual(digest, sha.digest())
    }

    fun install(noBackup: File, bundled: () -> InputStream) {
        val root = File(noBackup, YoutubeDL.baseName).also(::ensurePrivateDirectory)
        val dir = File(root, YoutubeDL.ytdlpDirName).also(::ensurePrivateDirectory).toPath()
        val binary = dir.resolve(YoutubeDL.ytdlpBin)
        if (verified(binary)) return
        val temp = Files.createTempFile(dir, "yt-dlp-", ".tmp")
        try {
            bundled().use { input ->
                Files.newOutputStream(temp, NOFOLLOW_LINKS).use { output -> input.copyTo(output, 64 * 1024) }
            }
            if (!verified(temp)) throw UserProblem("Не удалось проверить целостность движка загрузки.")
            Files.move(temp, binary, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}

internal const val METADATA_FILE = "metadata.json"
private val taskDirectory = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

// Transfer outputs are flat. Never recurse into another directory from a cleanup request.
internal fun discardTransfer(dir: File): Boolean {
    val path = dir.toPath()
    if (!taskDirectory.matches(dir.name) || !Files.isDirectory(path.parent ?: return false, NOFOLLOW_LINKS)) return false
    if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return Files.notExists(path, NOFOLLOW_LINKS)
    return try {
        Files.newDirectoryStream(path).use { entries ->
            for (file in entries) {
                if (Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.isSymbolicLink(file)) Files.deleteIfExists(file)
            }
        }
        Files.deleteIfExists(path)
        true
    } catch (_: IOException) { false }
}

/** A killed process may leave temporary media URLs. Do not follow links or touch resumable bytes. */
internal fun removeStaleMetadata(root: File): Boolean {
    if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) return true
    var clean = true
    Files.newDirectoryStream(root.toPath()).use { entries ->
        for (dir in entries) {
            if (!taskDirectory.matches(dir.fileName.toString()) || !Files.isDirectory(dir, NOFOLLOW_LINKS)) continue
            val metadata = dir.resolve(METADATA_FILE)
            if (Files.isRegularFile(metadata, NOFOLLOW_LINKS) && !metadata.toFile().delete()) clean = false
        }
    }
    return clean
}
