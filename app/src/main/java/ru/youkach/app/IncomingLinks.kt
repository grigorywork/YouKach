package ru.youkach.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent

private fun ClipData?.links(): Sequence<CharSequence?> = sequence {
    val clip = this@links ?: return@sequence
    // Never open a stream in an external provider on the UI thread.
    repeat(minOf(clip.itemCount, 16)) { index ->
        val item = clip.getItemAt(index)
        yield(item.text)
        item.uri?.takeIf { it.scheme == "https" || it.scheme == "http" }?.let { yield(it.toString()) }
    }
}

internal fun Context.clipboardLink(): Links.SupportedLink? = runCatching {
    val clip = getSystemService(ClipboardManager::class.java).primaryClip
    Links.firstPasted(clip.links())
}.getOrNull()

internal fun Intent.sharedLink(): Links.SupportedLink? = runCatching {
    if (action != Intent.ACTION_SEND || (type != "text/plain" && type != "text/uri-list")) return null
    val link = data?.takeIf { it.scheme == "https" || it.scheme == "http" }
    val extras = sequenceOf(getCharSequenceExtra(Intent.EXTRA_TEXT), link?.toString(), getCharSequenceExtra(Intent.EXTRA_SUBJECT))
    Links.firstPasted(extras + clipData.links())
}.getOrNull()
