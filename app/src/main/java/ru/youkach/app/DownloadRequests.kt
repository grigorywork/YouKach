package ru.youkach.app

import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File

/**
 * Metadata may contain expiring media URLs. Keep only the last two inspections,
 * return each at most once and never write them to the history database.
 */
internal class MetadataCache(
    private val now: () -> Long,
    private val ttlMillis: Long = 90_000L,
    private val maxChars: Int = 3_000_000
) {
    private data class Snapshot(val time: Long, val json: String)
    private val entries = linkedMapOf<String, Snapshot>()

    @Synchronized fun put(url: String, data: String) {
        entries.remove(url)
        if (data.isEmpty() || data.length > maxChars) return
        val time = now()
        entries.entries.removeAll { time - it.value.time >= ttlMillis }
        if (entries.size >= 2) entries.remove(entries.keys.first())
        entries[url] = Snapshot(time, data)
    }

    @Synchronized fun take(url: String): String? {
        val snapshot = entries.remove(url) ?: return null
        return snapshot.json.takeIf { now() - snapshot.time in 0 until ttlMillis }
    }
}

internal object DownloadRequests {
    private const val ROW = "%(.{id,title,duration,playlist_title,availability,live_status,url,webpage_url})j"
    private val extensions = setOf("mp4", "webm", "mkv", "mov")

    private fun request(url: String, metadata: File? = null): YoutubeDLRequest {
        require(Links.extract(url) == url)
        val command = if (metadata != null) {
            YoutubeDLRequest(emptyList()).addOption("--load-info-json", metadata.absolutePath)
        } else YoutubeDLRequest(url)
        return command
            .addOption("--ignore-config")
            .addOption("--no-plugin-dirs")
            .addOption("--no-remote-components")
            .addOption("--no-cache-dir")
            .addOption(if (Links.collection(url)) "--yes-playlist" else "--no-playlist")
            .addOption("--no-warnings")
            .addOption("--socket-timeout", 15)
            .addOption("--retries", 2)
            .addOption("--extractor-retries", 1)
    }

    fun list(url: String, metadata: File? = null): YoutubeDLRequest {
        require(Links.collection(url) && !PublicCollections.handles(url))
        return request(url, metadata)
            .addOption("--flat-playlist")
            .addOption("--lazy-playlist")
            .addOption("--skip-download")
            .addOption("--print", ROW)
    }

    fun inspect(url: String): YoutubeDLRequest {
        require(!Links.collection(url))
        return request(url).addOption("--dump-single-json").addOption("--skip-download")
    }

    fun download(t: Transfer, directory: File, metadata: File?, signature: String? = null, verify: Boolean = false): YoutubeDLRequest {
        require(!Links.collection(t.url) && validSelection(t.selector))
        require(when {
            t.isMp3 -> t.selector == AUDIO_MP3_SELECTOR
            t.isAudio -> t.selector == AUDIO_SELECTOR
            else -> t.ext in extensions
        })
        val auto = t.selector == "auto"
        val selector = Resume.selector(t, signature)
        val command = request(t.url, metadata)
        if (t.url.startsWith("https://my.mail.ru/")) {
            // My World sometimes advertises an HTTP URL even for a TLS-capable CDN.
            // Apply this after format selection, including when reusing inspected metadata.
            command.addCommands(listOf(
                "--replace-in-metadata", "video:url", "^http://", "https://",
                "--replace-in-metadata", "video:protocol", "^http$", "https"
            ))
        }
        command.addOption("-f", selector)
        if (!t.isAudio) command.addOption("--merge-output-format", if (auto) "mp4/webm/mkv" else t.ext)
        if (verify) return command.addOption("--simulate").addOption("--print", Resume.SIGNATURE)
        return command
            .addOption("--continue")
            .addCommands(listOf("--print-to-file", "before_dl:" + Resume.SIGNATURE, File(directory, Resume.FILE).absolutePath))
            .addOption("--newline")
            .addOption("--no-simulate")
            .addOption("--progress")
            .addOption("--print", ProgressReader.PLAN)
            .addOption("--progress-template", ProgressReader.BYTES)
            .addOption("--match-filter", "!is_live")
            .addOption("--concurrent-fragments", 4)
            .addOption("--progress-delta", "0.4")
            .addOption("--abort-on-unavailable-fragments")
            .addOption("-o", File(directory, "clip.%(ext)s").absolutePath)
    }

    fun output(directory: File): File {
        val file = directory.listFiles()?.singleOrNull {
            it.isFile && it.nameWithoutExtension == "clip" &&
                it.extension in extensions &&
                !java.nio.file.Files.isSymbolicLink(it.toPath())
        }
        if (file == null || file.length() == 0L) {
            throw UserProblem("Видео не получено. Проверьте ссылку ещё раз.")
        }
        return file
    }
}
