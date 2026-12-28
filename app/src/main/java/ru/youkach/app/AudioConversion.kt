package ru.youkach.app

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/** Only a completed download can be retried offline. The marker contains no source URL. */
internal object AudioSource {
    private const val MARKER = "audio.ready"
    private val sources = setOf("mp3","m4a","mp4","webm","mkv","mov","opus","ogg","aac","flac","wav","m4v","ts","weba")
    private fun valid(file: File) = file.nameWithoutExtension == "clip" && file.extension in sources &&
        Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() > 0L

    fun complete(dir: File): File {
        val source = dir.listFiles()?.singleOrNull(::valid)
            ?: throw UserProblem("Не удалось получить исходную запись.")
        val temp = File(dir, "audio.ready.tmp")
        temp.writeText(source.extension + "/" + source.length())
        Files.move(temp.toPath(), File(dir, MARKER).toPath(), StandardCopyOption.ATOMIC_MOVE)
        return source
    }

    fun cached(dir: File): File? {
        val ready = File(dir, MARKER)
        if (!Files.isRegularFile(ready.toPath(), LinkOption.NOFOLLOW_LINKS) || ready.length() !in 3..48) return null
        val data = ready.readText()
        val ext = data.substringBefore('/')
        if (ext !in sources) return null
        val source = File(dir, "clip.$ext")
        if (!valid(source) || source.length() != data.substringAfter('/').toLongOrNull())
            throw UserProblem("Исходный файл изменился. Удалите задание и добавьте ссылку заново.")
        return source
    }
}

/** One encoder per phone. The second worker may keep downloading or reuse a ready track. */
internal object AudioConversion {
    private val encoder = Semaphore(1)
    private data class Sound(val codec: String, val standalone: Boolean, val durationUs: Long, val channels: Int) {
        fun validFor(desired: String, source: Sound?): Boolean {
            if (!standalone || codec != desired) return false
            val expected = source?.durationUs ?: return true
            if (expected <= 0 || durationUs <= 0) return true
            return kotlin.math.abs(durationUs - expected) <= maxOf(500_000L, expected / 100)
        }
    }

    private fun inspect(file: File): Sound? {
        val parser = MediaExtractor()
        return try {
            parser.setDataSource(file.absolutePath)
            for (index in 0 until parser.trackCount) {
                val format = parser.getTrackFormat(index)
                val type = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!type.startsWith("audio/")) continue
                parser.selectTrack(index)
                // AAC encoder delay can put the first valid frame before timestamp zero.
                if (parser.sampleTrackIndex != index) continue
                if (android.os.Build.VERSION.SDK_INT >= 28 && parser.sampleSize <= 0L) continue
                return Sound(type, parser.trackCount == 1,
                    if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L,
                    if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0)
            }
            null
        } catch (_: java.io.IOException) { null }
        catch (_: IllegalArgumentException) { null }
        finally { parser.release() }
    }

    suspend fun finish(context: Context, task: Transfer, source: File, report: (DownloadProgress) -> Unit): File {
        require(task.isAudio)
        val mp3 = task.isMp3
        val desired = if (mp3) MediaFormat.MIMETYPE_AUDIO_MPEG else MediaFormat.MIMETYPE_AUDIO_AAC
        val sound = inspect(source)
        if (source.extension == task.ext && sound?.validFor(desired, null) == true) return source
        val output = File(source.parentFile, "converted." + task.ext)
        if (output.isFile && inspect(output)?.validFor(desired, sound) == true) return output
        report(DownloadProgress(source.length(), conversion = task.ext.uppercase()))
        return encoder.withPermit {
            val temp = File(source.parentFile, "audio.tmp")
            try {
                Files.deleteIfExists(temp.toPath())
                val codec = when {
                    sound?.codec == desired -> "copy"
                    mp3 -> "libmp3lame"
                    else -> "aac"
                }
                convert(context, source, temp, mp3, codec, sound?.channels ?: 0)
                currentCoroutineContext().ensureActive()
                if (inspect(temp)?.validFor(desired, sound) != true)
                    throw UserProblem("Не удалось проверить аудио. Исходная запись сохранена для повтора.")
                Files.move(temp.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE)
                output
            } finally {
                temp.delete()
            }
        }
    }

    private suspend fun convert(context: Context, source: File, temp: File, mp3: Boolean, codec: String, channels: Int) {
        val command = buildList {
            add(File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so").absolutePath)
            addAll(listOf("-nostdin","-nostats","-xerror","-v","error","-protocol_whitelist","file","-i",source.absolutePath,
                "-map","0:a:0","-vn","-sn","-dn","-map_metadata","-1","-map_chapters","-1","-c:a",codec))
            if (codec != "copy") {
                addAll(listOf("-threads", "1", "-b:a", if (mp3) "320k" else "256k"))
                if (mp3 && channels > 2) addAll(listOf("-ac", "2"))
            }
            addAll(listOf("-f", if (mp3) "mp3" else "ipod", "-n", temp.absolutePath))
        }
        val root = File(context.noBackupFilesDir, YoutubeDL.baseName + "/packages")
        val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(File("/dev/null"))
        builder.environment()["LD_LIBRARY_PATH"] = listOf("python","ffmpeg","aria2c").joinToString(":") {
            File(root, "$it/usr/lib").absolutePath
        }
        builder.environment()["TMPDIR"] = context.cacheDir.absolutePath
        val process = builder.start()
        val status = try {
            runInterruptible { process.waitFor() }
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor()
            }
        }
        if (status != 0 || temp.length() == 0L) {
            checkCapacity(context, requireNotNull(temp.parentFile), 1_048_576L)
            throw UserProblem("Не удалось извлечь звук. Проверьте аудиодорожку или повторите загрузку.")
        }
    }
}
