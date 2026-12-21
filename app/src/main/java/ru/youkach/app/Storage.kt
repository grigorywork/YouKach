package ru.youkach.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

private val mime = mapOf("mp4" to "video/mp4","webm" to "video/webm","mkv" to "video/x-matroska","mov" to "video/quicktime")

fun saveVideo(c: Context, file: File, task: Transfer): Pair<Uri,Long> {
    val name=cleanName(task.title)
    val type=mime.getValue(task.ext)
    val length=file.length()
    val uri=if (Build.VERSION.SDK_INT>=29) {
        val resolver=c.contentResolver
        val content=ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,"$name.${task.ext}")
            put(MediaStore.MediaColumns.MIME_TYPE,type)
            put(MediaStore.MediaColumns.RELATIVE_PATH,"${Environment.DIRECTORY_DOWNLOADS}/YouKach")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }
        val destination=checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,content))
        try {
            checkNotNull(resolver.openOutputStream(destination)).use { output ->
                file.inputStream().use { input -> check(input.copyTo(output,128*1024)==length) }
            }
            content.clear()
            content.put(MediaStore.MediaColumns.IS_PENDING,0)
            check(resolver.update(destination,content,null,null)==1)
            destination
        } catch (ex:Exception) {
            resolver.delete(destination,null,null)
            throw ex
        }
    } else {
        @Suppress("DEPRECATION")
        val dir=File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),"YouKach")
        check(dir.mkdirs() || dir.isDirectory)
        val temp=File.createTempFile(".youkach",".part",dir)
        try {
            check(file.inputStream().use { input -> temp.outputStream().use { input.copyTo(it,128*1024) } }==length)
            val target=publishLegacy(temp,dir,name,task.ext)
            android.media.MediaScannerConnection.scanFile(c,arrayOf(target.absolutePath), arrayOf(type), null)
            FileProvider.getUriForFile(c,"${c.packageName}.files",target)
        } finally { temp.delete() }
    }
    return uri to length
}

fun openVideo(context: Context,t: Transfer,share: Boolean) {
    try {
        val uri=Uri.parse(t.uri)
        val intent=if (share) Intent(Intent.ACTION_SEND).setType(mime[t.ext]).putExtra(Intent.EXTRA_STREAM,uri)
            else Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime[t.ext])
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(if (share) Intent.createChooser(intent,"Поделиться видео") else intent)
    } catch (_:Exception) {
        Toast.makeText(context,"Не удалось открыть файл. Проверьте «Загрузки» и наличие плеера.",Toast.LENGTH_LONG).show()
    }
}

// Reserve the final name atomically even if two workers finish simultaneously.
internal fun publishLegacy(temp: File, dir:File, name:String, ext:String):File {
    require(ext in mime && name == cleanName(name) && temp.parentFile==dir)
    var target=File(dir,"$name.$ext")
    var index=0
    while(!target.createNewFile()) { index++;target=File(dir,"$name ($index).$ext") }
    if(!temp.renameTo(target)) { target.delete();error("move failed") }
    return target
}
