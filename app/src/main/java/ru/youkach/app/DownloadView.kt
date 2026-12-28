package ru.youkach.app

internal enum class DownloadView {
    CARDS, COMPACT, LIST;

    companion object {
        fun restore(saved: String?, legacyCompact: Boolean): DownloadView =
            entries.firstOrNull { it.name == saved } ?: if (legacyCompact) COMPACT else CARDS
    }
}

internal fun pausedFraction(task: Transfer): Float {
    if (task.bytes <= 0L || task.partialBytes <= 0L) return 0f
    return (task.partialBytes.toDouble() / task.bytes).coerceIn(0.0, 1.0).toFloat()
}
