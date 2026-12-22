package ru.youkach.app

import android.content.Context
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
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
    }.getOrNull()
}

@Composable
internal fun Home(m:ScreenModel,jobs:List<Transfer>,start:(Transfer?)->Unit,layout:LayoutPolicy){
    val ctx=LocalContext.current
    val keyboard=LocalSoftwareKeyboardController.current
    val keyboardHidden = WindowInsets.ime.getBottom(LocalDensity.current) == 0
    val video=m.video
    val catalog=m.catalog
    val listing=catalog?.state?.collectAsStateWithLifecycle()?.value
    val modes = listOf("Видео", "Плейлист", "Канал")
    val modeIcons = listOf(R.drawable.ic_video, R.drawable.ic_playlist, R.drawable.ic_channel)
    val hints = if (layout.stackedSettings) listOf("Вставить ссылку", "Плейлист", "Канал")
        else listOf("Нажмите, чтобы вставить", "Плейлист YouTube", "Канал YouTube")
    val values=listing?.videos.orEmpty()
    val count=if(m.all) values.size-m.exceptions.size else m.exceptions.size
    val selected=m.option
    val history=jobs.firstOrNull { it.stage==Stage.FINISHED }
    val playlist = m.playlist
    val colors=MaterialTheme.colorScheme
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
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(vertical=6.dp)){
            if (m.input.isBlank() && m.problem == null && keyboardHidden) item(key = "intro") {
                Column(Modifier.fillMaxWidth().padding(top=14.dp,bottom=6.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    if (layout.compactIntro) {
                        Icon(painterResource(R.drawable.ic_download), null, Modifier.size(36.dp), tint = colors.primary)
                    } else Box(Modifier.size(198.dp,110.dp)) {
                        Box(Modifier.align(Alignment.CenterStart).padding(start=12.dp).rotate(-12f).size(116.dp,74.dp)
                            .background(Brush.linearGradient(listOf(Color(0xffa454f0),Color(0xff665ade),Color(0xff399de5))),RoundedCornerShape(14.dp)),contentAlignment=Alignment.Center) {
                            Icon(Icons.Default.PlayArrow,null,Modifier.size(54.dp),tint=Color.White)
                        }
                        Surface(Modifier.align(Alignment.BottomEnd).padding(bottom=6.dp,end=12.dp).rotate(10f).size(74.dp,80.dp),shape=RoundedCornerShape(18.dp),border=BorderStroke(1.dp,colors.outlineVariant)){
                            Icon(painterResource(R.drawable.ic_download),null,Modifier.padding(13.dp),tint=colors.primary)
                        }
                    }
                    Text("Видео в телефоне", fontSize = if (layout.compactIntro) 20.sp else 24.sp,
                        fontWeight=FontWeight.Bold, letterSpacing=(-.6).sp, textAlign=TextAlign.Center)
                    Note(if (layout.compactIntro) "Видео с 9 площадок" else "YouTube, VK Видео, RUTUBE и другие")
                }
            }
            item(key = "source-tabs") {
                val tabs = if (layout.scrollTabs) Modifier.horizontalScroll(rememberScrollState()) else Modifier
                Row(Modifier.fillMaxWidth().then(tabs)) {
                    modes.forEachIndexed { index,name->
                        val active=m.mode==index
                        val tab = if (layout.scrollTabs) Modifier.widthIn(min = 100.dp).width(IntrinsicSize.Max) else Modifier.weight(1f)
                        Column(tab, horizontalAlignment=Alignment.CenterHorizontally) {
                            TextButton(onClick={
                                if(index==1 && playlist!=null)analyze(playlist)
                                else if(!active){m.edit("");m.mode=index}
                            },contentPadding=PaddingValues(horizontal=4.dp),modifier=Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .semantics { role = Role.Tab; this.selected = active }) {
                                val tint = if (active) colors.primary else colors.onSurfaceVariant
                                val icon = painterResource(modeIcons[index])
                                if (layout.stackedSettings) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(icon, null, Modifier.size(19.dp), tint = tint)
                                        Spacer(Modifier.height(3.dp))
                                        Text(name, fontSize = 13.sp, maxLines = 1, color = tint)
                                    }
                                } else {
                                    Icon(icon, null, Modifier.size(18.dp), tint = tint)
                                    Spacer(Modifier.width(5.dp))
                                    Text(name, fontSize = 14.sp, maxLines = 1, color = tint)
                                }
                            }
                            HorizontalDivider(thickness=2.dp,color=if(active)colors.primary else Color.Transparent)
                        }
                    }
                }
            }
            item(key = "video-url") {
                OutlinedTextField(m.input, m::edit, singleLine = true, interactionSource = fieldPress, modifier = Modifier.fillMaxWidth(),
                    placeholder={Text(hints[m.mode],fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)},shape=MaterialTheme.shapes.medium,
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
            if(playlist!=null && m.mode==0)item {TextButton(onClick={analyze(playlist)}){Text("Открыть весь плейлист")}}
            if(m.loading)item {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Line("Получаем видео…"){ TextButton(onClick={m.edit(m.input)}){Text("Отменить")} }
            }
            m.problem?.let { problem->item {Text(problem,color=colors.error,fontSize=14.sp)} }
            if(video==null && listing==null && !m.loading) {
                item {
                    Surface(color=colors.surface,shape=MaterialTheme.shapes.medium,border=BorderStroke(1.dp,colors.outlineVariant)){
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
                item {
                    if(history==null)Note("Можно отправить ссылку прямо из приложения через «Поделиться» → YouKach.",Modifier.padding(horizontal=7.dp,vertical=5.dp))
                    else Panel(Modifier.clickable {openVideo(ctx,history,false)}) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LabelIcon(R.drawable.ic_recent, 16)
                            Note("Недавнее · ${platformName(history.url)}")
                        }
                        Line(history.title){Icon(Icons.Default.PlayArrow,"Открыть")}
                    }
                }
            }
            if(video!=null && selected!=null) item {
                val bitmap by produceState<ImageBitmap?>(null,video.cover){value=video.cover?.let {fetchCover(it)}}
                Panel {
                    bitmap?.let { Image(it,null,Modifier.fillMaxWidth().aspectRatio(16f/8.7f).clip(RoundedCornerShape(8.dp)),contentScale=ContentScale.Crop) }
                    Text(video.title,fontWeight=FontWeight.Bold,fontSize=18.sp,maxLines=3,overflow=TextOverflow.Ellipsis)
                    Note(listOfNotNull(video.platform,video.seconds.takeIf {it>0}?.let(::duration),selected.ext.uppercase(),
                        selected.bytes.takeIf {it>0}?.let {"≈ "+byteLabel(it)}).joinToString(" · "))
                    if(selected.silent)Text("Без звука · аудиодорожка недоступна",fontSize=13.sp,color=colors.error)
                    HorizontalDivider()
                    Line("Качество"){Picker(selected.label,video.options.map {it.label}){m.option=video.options[it]}}
                }
            }
            if(listing!=null){
                item {
                    if(listing.loading)LinearProgressIndicator(Modifier.fillMaxWidth())
                    Line(listing.name){TextButton(onClick={m.selectAll(!m.all||m.exceptions.isNotEmpty())}){Text(if(m.all&&m.exceptions.isEmpty())"Снять все" else "Выбрать все")}}
                    Note(if(listing.loading)"Найдено ${values.size} · выбрано $count" else "Выбрано $count из ${values.size}")
                    listing.problem?.let {Text(it,color=colors.error)}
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
        if(video!=null)Action("Скачать видео"){start(null)}
        if(listing!=null && values.isNotEmpty()) {
            Line("Качество"){ Limit(m) }
            val name=if(m.all && m.exceptions.isEmpty())if(listing.loading)"Скачать весь список" else "Скачать всё ($count)" else "Скачать ($count)"
            Action(name,count>0){start(null)}
        }
    }
}

@Composable
fun Downloads(m:ScreenModel,jobs:List<Transfer>,start:(Transfer?)->Unit){
    val ctx=LocalContext.current
    val scanning by m.queue.scanning.collectAsStateWithLifecycle()
    val warning by m.queue.warning.collectAsStateWithLifecycle()
    var confirm by rememberSaveable {mutableStateOf(false)}
    val busy=jobs.any {it.active} || scanning>0
    val sorted=remember(jobs){displayOrder(jobs)}
    LazyColumn(verticalArrangement=Arrangement.spacedBy(11.dp)) {
        item {
            Line("Загрузки"){
                if(busy)TextButton(onClick={m.queue.stopAll()}){Text("Отменить все")}
                else if(jobs.isNotEmpty())TextButton(onClick={confirm=true}){Text("Очистить историю")}
            }
            if(scanning>0)Note("Добавляем ролики в очередь…")
            warning?.let {Text(it,color=MaterialTheme.colorScheme.error)}
        }
        if(jobs.isEmpty())item {Panel {Text("Загрузок пока нет");TextButton(onClick={m.page=0}){Text("Добавить ссылку")}}}
        items(sorted,key={it.id}) {t->
            Panel {
                Text(t.title,maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.SemiBold)
                Note(listOfNotNull(platformName(t.url),if(t.selector!="auto" && t.quality>0)"${t.quality}p" else null,
                    t.ext.uppercase().takeIf { t.selector!="auto" || t.stage==Stage.FINISHED },
                    t.bytes.takeIf { it > 0 && t.stage != Stage.FETCHING }?.let {
                        if (t.stage == Stage.FINISHED) byteLabel(it) else "≈ " + byteLabel(it)
                    }).joinToString(" · "))
                DownloadStatus(m.queue, t)
                Row {
                    when(t.stage){
                        Stage.FINISHED->{
                            FilledTonalButton(onClick = { openVideo(ctx, t, false) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.PlayArrow, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Открыть видео", textAlign = TextAlign.Center)
                            }
                            Spacer(Modifier.width(6.dp))
                            IconButton(onClick = { openVideo(ctx, t, true) }) {
                                Icon(Icons.Default.Share, "Поделиться видео", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Stage.FAILED,Stage.CANCELED->TextButton(onClick={start(t)}){Text("Повторить")}
                        Stage.FETCHING,Stage.WAIT->TextButton(onClick={m.queue.cancel(t)}){Text("Отменить")}
                        Stage.SAVING->Unit
                    }
                }
            }
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Очистить историю?")},text={Text("Сохранённые видео останутся на устройстве.")},
        confirmButton={TextButton(onClick={m.queue.clear();confirm=false}){Text("Очистить")}},dismissButton={TextButton(onClick={confirm=false}){Text("Отмена")}})
}

@Composable
private fun DownloadStatus(queue: TransferQueue, task: Transfer) {
    val progress = if (task.stage == Stage.FETCHING) {
        val counters = queue.progress.collectAsStateWithLifecycle()
        // The other active download must not trigger recomposition of this row.
        val current by remember(queue, task.id) { derivedStateOf { counters.value[task.id] } }
        current
    } else null
    if (task.stage == Stage.FETCHING || task.stage == Stage.SAVING) {
        val percent = progress?.percent ?: -1
        if (percent >= 0) LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
        else LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    val color = if (task.stage == Stage.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Text(progress?.label ?: task.status, fontSize = 14.sp, color = color)
}
