package ru.youkach.app

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.core.net.toUri
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import java.net.URL
import javax.net.ssl.HttpsURLConnection

fun duration(seconds:Int):String {
    val clock="%02d:%02d".format(seconds/60%60,seconds%60)
    return if(seconds>=3600)"${seconds/3600}:$clock" else clock
}

private suspend fun fetchCover(link:String): ImageBitmap?=withContext(Dispatchers.IO){
    runCatching {
        val url=URL(link)
        if(url.protocol!="https" || url.userInfo!=null || url.port != -1 ||
            !VideoSites.coverHost(url.host))return@withContext null
        val conn=url.openConnection() as HttpsURLConnection
        conn.instanceFollowRedirects=false
        conn.connectTimeout=6000;conn.readTimeout=6000
        try {
            if(conn.responseCode!=200)return@withContext null
            val bytes=conn.inputStream.use { input ->
                val out=java.io.ByteArrayOutputStream()
                val buf=ByteArray(8192)
                while(true) {
                    currentCoroutineContext().ensureActive()
                    val n=input.read(buf)
                    if(n<0)break
                    if(out.size()+n>4*1024*1024)return@withContext null
                    out.write(buf,0,n)
                }
                out.toByteArray()
            }
            val opts=BitmapFactory.Options().apply {inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
            if(opts.outWidth !in 1..16000 || opts.outHeight !in 1..16000)return@withContext null
            while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize.coerceAtLeast(1)>1200)opts.inSampleSize=opts.inSampleSize.coerceAtLeast(1)*2
            opts.inJustDecodeBounds=false
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)?.asImageBitmap()
        } finally {conn.disconnect()}
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
}

@Composable
internal fun Home(
    m: ScreenModel, overview: QueueOverview, frames: VideoFrames,
    start: (Transfer?) -> Unit, layout: LayoutPolicy, scroll: LazyListState, share: Boolean
) {
    val ctx=LocalContext.current
    val keyboard=LocalSoftwareKeyboardController.current
    val keyboardHidden = WindowInsets.ime.getBottom(LocalDensity.current) == 0
    val video=m.video
    val catalog=m.catalog
    val listing=catalog?.state?.collectAsStateWithLifecycle()?.value
    val official = m.official
    val idle = video == null && listing == null && !m.loading && official == null
    val showLibrary = idle && !share && keyboardHidden && m.input.isBlank()
    val active = overview.visible
    val recent = remember(overview, showLibrary, m.showAllRecent) {
        when {
            !showLibrary -> emptyList()
            m.showAllRecent -> recentVideos(overview.jobs, all = true)
            else -> overview.recent
        }
    }
    val values=listing?.videos.orEmpty()
    val count=if(m.all) values.size-m.exceptions.size else m.exceptions.size
    val selected=m.option
    val playlist = m.playlist
    val colors=MaterialTheme.colorScheme
    fun openExternal(url: String) {
        try {
            ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri()))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(ctx, "Не найдено приложение для открытия ссылки", Toast.LENGTH_SHORT).show()
        }
    }
    val analyze:(String)->Unit = { value->keyboard?.hide();m.open(value) }
    val paste: (Boolean) -> Unit = { check ->
        val url = ctx.clipboardLink()
        if (url == null) Toast.makeText(ctx, "Скопируйте ссылку на видео", Toast.LENGTH_SHORT).show()
        else {
            if (check) keyboard?.hide()
            m.paste(url, checkNow = check)
        }
    }
    val fieldPress = remember { MutableInteractionSource() }
    // Focus changes and recomposition never read the clipboard.
    LaunchedEffect(fieldPress) {
        fieldPress.interactions.collect { event ->
            if (event is PressInteraction.Release && m.input.isEmpty()) {
                ctx.clipboardLink()?.let { m.paste(it) }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f),state = scroll,verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(vertical=6.dp)){
            if (m.input.isBlank() && m.problem == null && keyboardHidden) item(key = "intro") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (layout.compactIntro) {
                        Icon(painterResource(R.drawable.ic_download), null, Modifier.size(32.dp), tint = colors.primary)
                    } else Box(Modifier.size(112.dp,60.dp)) {
                        Box(Modifier.align(Alignment.CenterStart).padding(start=4.dp).rotate(-12f).size(73.dp,45.dp)
                            .background(Brush.linearGradient(listOf(Color(0xffa454f0),Color(0xff665ade),Color(0xff399de5))),RoundedCornerShape(9.dp)),contentAlignment=Alignment.Center) {
                            Icon(Icons.Default.PlayArrow,null,Modifier.size(32.dp),tint=Color.White)
                        }
                        Surface(Modifier.align(Alignment.BottomEnd).padding(bottom=4.dp,end=4.dp).rotate(10f).size(46.dp,49.dp),shape=RoundedCornerShape(11.dp),border=BorderStroke(1.dp,colors.outlineVariant)){
                            Icon(painterResource(R.drawable.ic_download),null,Modifier.padding(8.dp),tint=colors.primary)
                        }
                    }
                }
            }
            item(key = "video-url") {
                OutlinedTextField(m.input, m::edit, singleLine = true, interactionSource = fieldPress, modifier = Modifier.fillMaxWidth(),
                    placeholder={Text("Вставьте ссылку",fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)},shape=RoundedCornerShape(24.dp),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri,imeAction=ImeAction.Go),
                    keyboardActions=KeyboardActions(onGo={analyze(m.input)}),
                    leadingIcon = {
                        if (m.input.isNotEmpty()) IconButton(onClick = { m.edit("") }) {
                            Icon(Icons.Default.Close, "Очистить ссылку")
                        } else Icon(painterResource(R.drawable.ic_link), null, Modifier.size(20.dp))
                    },
                    trailingIcon = {
                        IconButton(onClick = { paste(false) }) {
                            Icon(painterResource(R.drawable.ic_clip), "Вставить из буфера", tint = colors.primary)
                        }
                    },
                    colors=OutlinedTextFieldDefaults.colors(unfocusedBorderColor=colors.outlineVariant,unfocusedContainerColor=colors.surface,focusedContainerColor=colors.surface))
            }
            if (m.input.isBlank() && keyboardHidden) item(key = "hint") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_magic), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    Note("Видео, плейлист или канал")
                }
            }
            if (official != null) item(key = "official-music") {
                Panel {
                    Text("Яндекс Музыка", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Note("Для офлайн-прослушивания откройте запись в Яндекс Музыке. Сохранение зависит от подписки и доступности записи.")
                    Button(onClick = { openExternal(official) }, modifier = Modifier.fillMaxWidth()) {
                        LabelIcon(R.drawable.ic_track)
                        Text("Открыть в Яндекс Музыке")
                    }
                }
            }
            if(playlist!=null && m.hasPlaylistChoice)item {TextButton(onClick={analyze(playlist)}){Text("Открыть весь плейлист")}}
            if(m.loading)item {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Line(if (m.audioMode) "Проверяем звук…" else "Получаем видео…"){ TextButton(onClick={m.edit(m.input)}){Text("Отменить")} }
            }
            m.problem?.let { problem->item {Text(problem,color=colors.error,fontSize=14.sp)} }
            if (idle) {
                item {
                    Surface(color=colors.surface,shape=RoundedCornerShape(24.dp),border=BorderStroke(1.dp,colors.outlineVariant)){
                        Row(Modifier.fillMaxWidth().padding(horizontal=13.dp),verticalAlignment=Alignment.CenterVertically){
                            LabelIcon(R.drawable.ic_quality)
                            Text("Качество",Modifier.weight(1f));Limit(m)
                        }
                    }
                }
                item {
                    if(m.input.isBlank())Button(onClick={paste(true)},modifier=Modifier.fillMaxWidth().heightIn(min=50.dp),shape=MaterialTheme.shapes.small){
                        Icon(painterResource(R.drawable.ic_clip),null);Spacer(Modifier.width(10.dp));Text("Вставить и проверить",fontWeight=FontWeight.SemiBold)
                    }
                    else Button(onClick={analyze(m.input)},modifier=Modifier.fillMaxWidth().heightIn(min=50.dp),shape=MaterialTheme.shapes.small){
                        LabelIcon(R.drawable.ic_link)
                        Text(if(m.problem!=null)"Попробовать снова" else "Проверить ссылку")
                    }
                }
                if (showLibrary) {
                    if (active.isNotEmpty()) item(key = "active") {
                        ActiveVideos(m.queue, active, start)
                    }
                    recentSection(recent, frames, m.showAllRecent) { m.showAllRecent = !m.showAllRecent }
                }
            }
            if (video != null || values.isNotEmpty() || listing?.loading == true) item(key = "media-mode") {
                MediaMode(m.audioMode, video == null || video.options.isNotEmpty(), m::chooseAudio)
            }
            if (video != null && selected == null && m.audioMode) item(key = "silent") {
                Text("В записи нет доступной звуковой дорожки. Можно сохранить видео без звука.", color = colors.error)
            }
            if(video!=null && selected!=null) item(key = "selected-video") {
                val bitmap = key(video.cover) {
                    produceState<ImageBitmap?>(null) { value = video.cover?.let { fetchCover(it) } }.value
                }
                Panel {
                    AnimatedVisibility(bitmap != null, enter = expandVertically(tween(RESIZE_MS)) + fadeIn(tween(REVEAL_MS))) {
                        bitmap?.let {
                            Image(it, null, Modifier.fillMaxWidth().aspectRatio(16f / 8.7f)
                                .clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                        }
                    }
                    Text(video.title,fontWeight=FontWeight.Bold,fontSize=18.sp,maxLines=3,overflow=TextOverflow.Ellipsis)
                    Note(listOfNotNull(video.platform,video.seconds.takeIf {it>0}?.let(::duration),selected.ext.uppercase(),
                        selected.bytes.takeIf {it>0}?.let {"≈ "+byteLabel(it)}).joinToString(" · "))
                    if(selected.silent)Text("Без звука · аудиодорожка недоступна",fontSize=13.sp,color=colors.error)
                    if (selected.isAudio) Note("Только звук") else {
                        HorizontalDivider()
                        Line("Качество"){Picker(selected.label,video.options.map {it.label}){m.chooseVideoOption(video.options[it])}}
                    }
                }
            }
            if (listing != null) {
                item(key = "playlist-summary") {
                    if (listing.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    when {
                        values.isNotEmpty() -> {
                            val full = m.all && m.exceptions.isEmpty()
                            Line(listing.name) {
                                TextButton(onClick = { m.selectAll(!full) }) {
                                    Text(if (full) "Снять все" else "Выбрать все")
                                }
                            }
                            Note(if (listing.loading) "Найдено ${values.size} · выбрано $count"
                                else "Выбрано $count из ${values.size}")
                            listing.problem?.let { Text(it, color = colors.error) }
                        }
                        listing.loading -> Line("Получаем список…") {
                            TextButton(onClick = { m.edit(m.input) }) { Text("Отменить") }
                        }
                        else -> Panel {
                            Text(listing.problem.orEmpty().ifBlank { "В списке нет доступных видео." },
                                color = colors.error, fontSize = 14.sp)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { analyze(m.input) }, modifier = Modifier.weight(1f, fill = false)) {
                                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Попробовать снова")
                                }
                                if (catalog.url.startsWith(VkLinks.PLAYLIST) || catalog.url.startsWith(VkLinks.CHANNEL)) {
                                    TextButton(onClick = { openExternal(catalog.url) }) { Text("Открыть ВК") }
                                }
                            }
                        }
                    }
                }
                items(values,key={it.url}) { entry->
                    Surface(onClick={m.choose(entry.url)},modifier=Modifier.semantics { this.selected = m.marked(entry.url) },shape=MaterialTheme.shapes.small,border=BorderStroke(1.dp,colors.outlineVariant),color=if(m.marked(entry.url))colors.primaryContainer else colors.surface){
                        Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text(entry.title,maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium,fontSize=14.sp)
                                if(entry.duration>0)Note(duration(entry.duration))
                            }
                            Checkbox(checked=m.marked(entry.url),onCheckedChange=null,modifier=Modifier.padding(start=10.dp))
                        }
                    }
                }
            }
        }
        if (video != null && selected != null)
            Action(if (selected.isAudio) "Скачать аудио" else "Скачать видео") { start(null) }
        if(listing!=null && values.isNotEmpty()) {
            if (m.audioMode) Note(m.audioLabel + " · Каждый файл отдельно")
            else Line("Качество"){ Limit(m) }
            val full = m.all && m.exceptions.isEmpty()
            val name = when {
                m.audioMode && full && listing.loading -> "Скачать весь список"
                m.audioMode -> "Скачать аудио ($count)"
                full && listing.loading -> "Скачать весь список"
                full -> "Скачать всё ($count)"
                else -> "Скачать ($count)"
            }
            Action(name,count>0){start(null)}
        }
    }
}

@Composable
private fun MediaMode(audio: Boolean, hasVideo: Boolean, select: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(26.dp)
    Surface(color = colors.surface, shape = shape, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.fillMaxWidth().padding(4.dp).selectableGroup()) {
            for (sound in listOf(false, true)) {
                val checked = sound == audio
                val enabled = sound || hasVideo
                val color = when {
                    !enabled -> colors.onSurface.copy(alpha = .38f)
                    checked -> colors.primary
                    else -> colors.onSurface
                }
                val fill by androidx.compose.animation.animateColorAsState(
                    if (checked) colors.primaryContainer else Color.Transparent, tween(REVEAL_MS), label = "format")
                Row(Modifier.weight(1f).clip(shape).background(fill)
                    .selectable(checked, enabled = enabled, role = Role.Tab) { select(sound) }
                    .heightIn(min = 44.dp).padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(if (sound) R.drawable.ic_track else R.drawable.ic_video),
                        null, Modifier.size(20.dp), tint = color)
                    Spacer(Modifier.width(7.dp))
                    Text(if (sound) "Аудио" else "Видео", color = color,
                        fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}
