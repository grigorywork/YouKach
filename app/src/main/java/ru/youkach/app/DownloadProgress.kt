package ru.youkach.app

// Decimal units agree with the Android Files app. Keep one decimal digit without floating-point labels.
private val units = arrayOf("Б", "КБ", "МБ", "ГБ", "ТБ", "ПБ", "ЭБ")
internal fun byteLabel(bytes: Long): String {
    val size = bytes.coerceAtLeast(0)
    if (size < 1000L) return "$size Б"
    var unit = 1
    var divisor = 1000L
    while (unit < units.lastIndex && size / divisor >= 1000) {
        unit++
        divisor *= 1000
    }
    val tenth = divisor / 10
    val scaled = size / tenth + if (size % tenth >= tenth / 2) 1 else 0
    if (scaled == 10_000L && unit < units.lastIndex) return "1 ${units[unit+1]}"
    val fraction = if (scaled % 10 == 0L) "" else ",${scaled % 10}"
    return "${scaled / 10}$fraction ${units[unit]}"
}

internal data class DownloadProgress(
    val downloaded: Long,
    val total: Long = 0,
    val estimated: Boolean = false,
    val finished: Boolean = false,
    val merging: Boolean = false,
    val bytesPerSecond: Long = 0L,
    val conversion: String = ""
) {
    val speedLabel get() = bytesPerSecond.takeIf { it > 0 && !finished && !merging && conversion.isEmpty() }?.let { byteLabel(it) + "/с" }
    val percent: Int get() = when {
        conversion.isNotEmpty() || merging || total <= 0 -> -1
        finished -> 100
        else -> (downloaded.toDouble() / total * 100).toInt().coerceIn(0, 99)
    }
    val label: String get() = if (percent >= 0) "$sizeLabel · $percent%" else sizeLabel
    val sizeLabel: String get() = when {
        conversion.isNotEmpty() -> "Аудио $conversion"
        merging -> "Объединяем дорожки · ${byteLabel(downloaded)}"
        total <= 0 -> "Скачано ${byteLabel(downloaded)} · размер неизвестен"
        else -> "${byteLabel(downloaded)} из ${if (estimated) "≈ " else ""}${byteLabel(total)}"
    }
}

/** Per-request state. A separate video and audio track must not reset the overall byte counter. */
internal class ProgressReader(task: Transfer) {
    private val hint = task.bytes.takeIf { it > 0 } ?: 0L
    private var expected = if ('+' in task.selector) 2 else 1
    private var planned = hint
    private var estimate = true
    private val tracks = mutableMapOf<String, Part>()
    private data class Part(val done: Long, val total: Long, val estimate: Boolean, val finished: Boolean, val speed: Long)

    private fun number(value: String): Long? =
        value.substringBefore('.').toLongOrNull()?.takeIf { it in 0..Long.MAX_VALUE/2 }

    fun accept(line: String): DownloadProgress? {
        if (line.length > 256 || !line.startsWith("YK")) return null
        val values = line.split('|',limit=8)
        if (values[0] == "YKPLAN" && values.size == 4) {
            expected = when (values[1]) { "1" -> 1; "2" -> 2; else -> return null }
            tracks.clear()
            val exact = number(values[2])?.takeIf { it > 0 }
            planned = exact ?: number(values[3])?.takeIf { it > 0 } ?: hint
            estimate = exact == null
            return DownloadProgress(0, planned, estimate)
        }
        if (values[0] != "YKBYTES" || values.size !in 6..7) return null
        val speed = when (val value = values.getOrNull(6)) {
            null, "NA", "None" -> 0L
            else -> value.toLongOrNull()?.takeIf { it >= 0 } ?: return null
        }
        val finished = when (values[1]) { "finished" -> true; "downloading" -> false; else -> return null }
        val id = values[2]
        if (id.isBlank() || (tracks.size >= expected && id !in tracks)) return null
        val total = number(values[4])?.takeIf { it > 0 }
        val done = number(values[3]) ?: if (finished) total ?: return null else return null
        val partSize = if (finished) done else total ?: number(values[5]) ?: 0
        val part = Part(done, partSize, !finished && total == null, finished, if (finished) 0 else speed)
        if (tracks.put(id, part) == part) return null
        val amount = tracks.values.sumOf { it.done }
        val complete = tracks.size == expected && tracks.values.all { it.finished }
        val known = tracks.size == expected && tracks.values.all { it.total > 0 }
        val combined = if (known) tracks.values.sumOf { it.total } else planned
        val approx = if (known) tracks.values.any { it.estimate } else estimate
        // Discard a stale estimate rather than showing more bytes than the alleged total.
        return DownloadProgress(amount, combined.takeIf { it >= amount } ?: 0L, approx,
            finished = complete, merging = complete && expected > 1, bytesPerSecond = part.speed)
    }

    companion object {
        const val PLAN = "before_dl:YKPLAN|%(requested_formats.1.format_id&2|1)s|%(filesize)s|%(filesize_approx)s"
        const val BYTES = "download:YKBYTES|%(progress.status)s|%(info.format_id)s|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)d"
    }
}
