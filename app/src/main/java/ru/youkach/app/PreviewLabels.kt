package ru.youkach.app

internal fun legacyFrameSize(width: Int, height: Int): Pair<Int, Int>? {
    if (width <= 0 || height <= 0 || width.toLong() * height > 2560L * 1440) return null
    val scale = minOf(1.0, 480.0 / width, 360.0 / height)
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

internal fun previewSeconds(millis: Long?): Int = when {
    millis == null || millis <= 0 -> 0
    else -> (millis / 1000).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
}

internal val Transfer.openLabel get() = if (isAudio) "Открыть аудио" else "Открыть видео"
internal val Transfer.shareLabel get() = if (isAudio) "Поделиться аудио" else "Поделиться видео"

internal fun videoDetails(task: Transfer, resolution: Int, compact: Boolean): String {
    // With automatic quality, task.quality is a ceiling, not the actual resolution.
    val actual = resolution.takeIf { it > 0 } ?: task.quality.takeIf { task.selector != "auto" && it > 0 }
    val quality = if (task.isAudio) task.ext.uppercase() else actual?.let { "${it}p" } ?: task.ext.uppercase()
    val size = task.bytes.takeIf { it > 0 }?.let(::byteLabel)
    return if (compact) listOfNotNull(quality, size).joinToString(" · ")
    else listOfNotNull("${platformName(task.url)} · $quality", size).joinToString("\n")
}
