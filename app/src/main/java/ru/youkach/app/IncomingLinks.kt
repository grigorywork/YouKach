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
        yield(item.uri?.toString())
    }
}

internal fun Context.clipboardLink(): String? = runCatching {
    val clip = getSystemService(ClipboardManager::class.java).primaryClip
    Links.firstPasted(clip.links())
}.getOrNull()

internal fun Intent.sharedLink(): String? = runCatching {
    if (action != Intent.ACTION_SEND) return null
    val extras = sequenceOf(getCharSequenceExtra(Intent.EXTRA_TEXT), dataString, getCharSequenceExtra(Intent.EXTRA_SUBJECT))
    Links.firstPasted(extras + clipData.links())
}.getOrNull()
