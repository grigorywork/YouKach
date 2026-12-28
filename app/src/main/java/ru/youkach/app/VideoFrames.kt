package ru.youkach.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class VideoFrame(val bitmap: Bitmap?, val seconds: Int, val resolution: Int)

// Shared across the two lists for one screen lifetime. Nothing is written to disk.
internal class VideoFrames {
    private val cache = object : LruCache<String, VideoFrame>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: VideoFrame) = 256 + (value.bitmap?.allocationByteCount ?: 0)
    }

    fun cached(task: Transfer) = if (task.isAudio) null else cache.get(task.id)

    fun forget(ids: Set<String>) {
        for (id in ids) cache.remove(id)
    }

    suspend fun load(context: Context, task: Transfer): VideoFrame? = if (task.isAudio) null else withContext(decoder) {
        currentCoroutineContext().ensureActive()
        cached(task)?.let { return@withContext it }
        val uri = savedDocument(context.packageName, task) ?: return@withContext null
        val frame = try {
            // Use an already validated document descriptor. Never open a remote video URL.
            context.contentResolver.openFileDescriptor(uri, "r")?.use { file ->
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(file.fileDescriptor)
                    val width = reader.number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    val height = reader.number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    val millis = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    VideoFrame(reader.firstFrame(width, height), previewSeconds(millis), minOf(width, height))
                } finally {
                    reader.release()
                }
            }
        } catch (_: Exception) {
            // Files can move, lose their read grant or use a codec unavailable on this device.
            null
        }
        currentCoroutineContext().ensureActive()
        frame?.also { cache.put(task.id, it) }
    }

    private fun MediaMetadataRetriever.number(key: Int) = extractMetadata(key)?.toIntOrNull() ?: 0

    private fun MediaMetadataRetriever.firstFrame(width: Int, height: Int): Bitmap? {
        val sync = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        if (Build.VERSION.SDK_INT >= 27) return getScaledFrameAtTime(0L, sync, 480, 360)
        // Android 8.0 can only extract full frames. Bound that allocation before decoding.
        val size = legacyFrameSize(width, height) ?: return null
        val raw = getFrameAtTime(0L, sync) ?: return null
        val (w, h) = if ((raw.width > raw.height) == (width > height)) size else size.second to size.first
        val scaled = raw.scale(w, h)
        if (raw !== scaled) raw.recycle()
        return scaled
    }

    private companion object {
        val decoder = Dispatchers.IO.limitedParallelism(1)
    }
}
