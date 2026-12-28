package ru.youkach.app

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat

// Keep the proof in the application's database, outside the user-selected download folder.
internal class AudioCheckpoint(val saved: String?, val save: (title: String, proof: String) -> Unit)

internal fun changedAudio() = UserProblem("Исходный файл изменился. Удалите задание и добавьте ссылку заново.")

/** Hash the complete input, never a partial download or the temporary encoder output. */
internal class AudioInput(private val path: Path) {
    private fun attributes() = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    private val initial = attributes()

    fun check() {
        val now = attributes()
        if (!now.isRegularFile || now.size() <= 0 || path.toRealPath() != path ||
            now.size() != initial.size() || now.fileKey() != initial.fileKey() ||
            now.lastModifiedTime() != initial.lastModifiedTime()) throw changedAudio()
    }

    fun proof(t: Transfer, stop: Stop): String {
        check()
        val hash = MessageDigest.getInstance("SHA-256")
        for (field in listOf("YK-audio-1",t.id,t.url,t.folder,t.ext,t.selector,path.fileName.toString(),initial.size().toString())) {
            hash.update(field.toByteArray())
            hash.update(0.toByte())
        }
        val buffer = ByteArray(256 * 1024)
        var read = 0L
        Files.newInputStream(path,NOFOLLOW_LINKS).use { input ->
            while (true) {
                stop.check()
                val count = input.read(buffer)
                if (count < 0) break
                read += count
                if (read > initial.size()) throw changedAudio()
                hash.update(buffer,0,count)
            }
        }
        if (read != initial.size()) throw changedAudio()
        check()
        return HexFormat.of().formatHex(hash.digest())
    }
}
