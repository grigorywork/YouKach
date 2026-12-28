package ru.youkach.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

@Composable
fun Style(m:ScreenModel,content:@Composable ()->Unit){
    val dark=when(m.theme){1->false;2->true;else->isSystemInDarkTheme()}
    fun shade(a:Long,b:Long)=Color(if(dark)b else a)
    val ink=shade(0xff202235,0xfff0f1f8)
    val muted=shade(0xff62667d,0xffb2b6ca)
    val edge=shade(0xffdde0ea,0xff42465c)
    val paper=shade(0xfff5f6fa, if (m.glass) 0xff0c0e23 else 0xff171923)
    val white=shade(0xffffffff, if (m.glass) 0xff191c31 else 0xff222533)
    val accent=listOf(shade(0xff006782,0xff57ddfc),shade(0xff5542a4,0xffcebbff),shade(0xff16664e,0xff5af3cd))[m.accent]
    val colors=(if(dark) darkColorScheme() else lightColorScheme()).copy(primary=accent,onPrimary=shade(0xffffffff,0xff071d2b),
        primaryContainer=lerp(white,accent,.12f),onPrimaryContainer=accent,surface=white,background=paper,
        onBackground=ink,onSurface=ink,onSurfaceVariant=muted,outlineVariant=edge,outline=muted,
        surfaceContainer=white,surfaceContainerHigh=white,surfaceContainerLow=white)
    val shape=RoundedCornerShape(if(m.glass)14.dp else 11.dp)
    MaterialTheme(colorScheme=colors,shapes=Shapes(medium=shape,small=RoundedCornerShape(8.dp))) {
        CompositionLocalProvider(LocalContentColor provides colors.onBackground,content=content)
    }
}

@Composable
internal fun Screen(m: ScreenModel, share: Boolean, close: () -> Unit, start: (Transfer?) -> Unit) {
    val colors = MaterialTheme.colorScheme
    // Keep counters, active rows and recent files on the same immutable snapshot.
    // A long playlist must not block input or enqueue one UI update per page.
    val snapshots = remember(m.queue) {
        m.queue.items.map(::QueueOverview).flowOn(Dispatchers.Default).conflate()
    }
    val overview by snapshots.collectAsStateWithLifecycle(remember { QueueOverview(emptyList()) })
    val busy = overview.count
    val frames = remember { VideoFrames() }
    val homeScroll = rememberLazyListState()
    val downloadsScroll = rememberLazyListState()
    val route = m.route
    val entrance = rememberEntrance(route)
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val layout = layoutPolicy(
        (window.width / density.density).toInt().coerceAtMost(650),
        (window.height / density.density).toInt(), density.fontScale, busy > 0,
        share || WindowInsets.ime.getBottom(density) > 0
    )
    val background = if (m.glass) Modifier.background(Brush.linearGradient(listOf(
        lerp(colors.background, colors.primary, .13f), colors.background,
        lerp(colors.background, Color(0xff9951ee), .15f)
    ))) else Modifier.background(colors.background)
    val insets = Modifier.windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
    Box(Modifier.fillMaxSize().then(background).then(insets), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 650.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            TopBar(m, share, close, busy, layout.iconNavigation, entrance)
            Box(Modifier.weight(1f).fillMaxWidth().enterPage(entrance)) {
                when (route) {
                    Route.HOME_SETTINGS, Route.DOWNLOAD_SETTINGS -> Settings(m, layout.stackedSettings)
                    Route.DOWNLOADS -> Downloads(m, overview.jobs, frames, start, downloadsScroll)
                    Route.HOME -> Home(m, overview, frames, start, layout, homeScroll, share)
                }
            }
        }
    }
}

@Composable
private fun TopBar(m: ScreenModel, share: Boolean, close: () -> Unit, busy: Int, compact: Boolean, entrance: Entrance?) {
    val route = m.route
    val downloads = route == Route.DOWNLOADS
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).enterPage(entrance, header = true), verticalAlignment = Alignment.CenterVertically) {
        if (route.settings) {
            IconButton(onClick = { m.route = route.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
            Text("Настройки", Modifier.padding(start = 9.dp).weight(1f),
                fontSize = 22.sp, letterSpacing = (-.7).sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else Spacer(Modifier.weight(1f))
        if (share) {
            IconButton(onClick = close) { Icon(Icons.Default.Close, "Закрыть") }
        } else if (!route.settings) {
            val label = when {
                downloads -> "К ссылке"
                busy > 0 -> "Загрузки ($busy)"
                else -> "Загрузки"
            }
            val navigate = { m.route = if (downloads) Route.HOME else Route.DOWNLOADS }
            if (downloads) {
                TextButton(onClick = navigate) {
                    LabelIcon(R.drawable.ic_link)
                    Text(label)
                }
            } else {
                val colors = MaterialTheme.colorScheme
                FilledTonalButton(onClick = navigate,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.primaryContainer, contentColor = colors.primary),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp)) {
                    Icon(painterResource(R.drawable.ic_download), if (compact) label else null, Modifier.size(20.dp))
                    if (!compact) {
                        Spacer(Modifier.width(7.dp))
                        Text("Загрузки", fontWeight = FontWeight.SemiBold)
                    }
                    DownloadBadge(busy)
                }
            }
            IconButton(onClick = { m.route = route.openSettings() }) { Icon(Icons.Default.Settings, "Настройки") }
        }
    }
}

@Composable
private fun DownloadBadge(count: Int) {
    // When the last jobs finish together, the exiting badge keeps its last real count.
    var last by remember { mutableIntStateOf(0) }
    val shown = badgeCount(count, last)
    SideEffect { last = shown }
    AnimatedVisibility(count > 0,
        enter = fadeIn(tween(REVEAL_MS)) + expandHorizontally(tween(REVEAL_MS)),
        exit = fadeOut(tween(120)) + shrinkHorizontally(tween(120))) {
        Badge(Modifier.padding(start = 9.dp), containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary) {
            AnimatedContent(shown, transitionSpec = {
                val sign = if (targetState > initialState) 1 else -1
                val enter = fadeIn(tween(REVEAL_MS)) + slideInVertically(tween(REVEAL_MS)) { sign * it / 2 }
                val exit = fadeOut(tween(110)) + slideOutVertically(tween(110)) { -sign * it / 2 }
                (enter togetherWith exit).using(SizeTransform { _, _ -> tween(REVEAL_MS) })
            }, label = "Число загрузок") { value ->
                Text(if (value == 100) "99+" else value.toString(), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun LabelIcon(resource: Int, size: Int = 19) {
    Icon(painterResource(resource), null, Modifier.size(size.dp))
    Spacer(Modifier.width(6.dp))
}

@Composable fun Note(text:String,modifier:Modifier=Modifier)=Text(text,modifier,fontSize=12.sp,lineHeight=17.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
@Composable fun Panel(modifier:Modifier=Modifier, marked:Boolean=false, body:@Composable ColumnScope.()->Unit) {
    val c=MaterialTheme.colorScheme
    val fill = if (marked) lerp(c.surface, c.primary, .10f) else c.surface.copy(alpha = .93f)
    val border = if (marked) BorderStroke(2.dp, c.primary) else BorderStroke(1.dp, c.outlineVariant)
    Surface(modifier.fillMaxWidth(), color = fill, shape = MaterialTheme.shapes.medium, border = border) {
        Column(Modifier.padding(13.dp),verticalArrangement=Arrangement.spacedBy(9.dp),content=body)
    }
}
@Composable fun Action(label:String,enabled:Boolean=true,click:()->Unit) {
    Button(onClick=click,enabled=enabled,shape=MaterialTheme.shapes.small,modifier=Modifier.fillMaxWidth().heightIn(min=50.dp)) {
        Icon(painterResource(R.drawable.ic_download),null,Modifier.size(20.dp))
        Spacer(Modifier.width(9.dp)); Text(label,fontWeight=FontWeight.SemiBold,fontSize=15.sp)
    }
}
@Composable fun Picker(label:String,values:List<String>,pick:(Int)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick={expanded=true}) { Text(label);Icon(Icons.Default.ArrowDropDown,"Выбрать") }
        DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
            values.forEachIndexed { index,item -> DropdownMenuItem(text={Text(item)},onClick={pick(index);expanded=false}) }
        }
    }
}
val limits=listOf(0,2160,1080,720,480,360)
val labels=limits.map { if(it==0)"Лучшее" else "До ${it}p" }
@Composable fun Limit(m:ScreenModel) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            if (m.preferAudio) {
                LabelIcon(R.drawable.ic_track, 18)
                Text(m.audioLabel)
            } else Text(labels[limits.indexOf(m.limit)])
            Icon(Icons.Default.ArrowDropDown, "Выбрать")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (asMp3 in listOf(true, false)) {
                DropdownMenuItem(text = { Text(if (asMp3) "Аудио MP3" else "Аудио M4A") },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_track), null) },
                    trailingIcon = { if (m.preferAudio && asMp3 == m.mp3) Icon(Icons.Default.Check, "Выбрано") },
                    onClick = { m.setFormat(if (asMp3) AUDIO_MP3_LIMIT else AUDIO_LIMIT); expanded = false })
            }
            HorizontalDivider()
            labels.forEachIndexed { index, title ->
                DropdownMenuItem(text = { Text(title) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_video), null) },
                    trailingIcon = { if (!m.preferAudio && limits[index] == m.limit) Icon(Icons.Default.Check, "Выбрано") },
                    onClick = {
                        expanded = false
                        m.setFormat(limits[index])
                    })
            }
        }
    }
}
@Composable fun Line(name:String,body:@Composable ()->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(name,Modifier.weight(1f),fontWeight=FontWeight.Medium,fontSize=14.sp)
        body()
    }
}
@Composable private fun SettingLine(name: String, stacked: Boolean, body: @Composable () -> Unit) {
    if (stacked) {
        Column(Modifier.fillMaxWidth()) {
            Text(name, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            body()
        }
    } else Line(name, body)
}

@Composable fun Settings(m:ScreenModel, stacked: Boolean){
    val folders = m.folders
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) m.selectFolder(uri)
    }
    var pickerError by remember { mutableStateOf(false) }
    val themes=listOf("Системная","Светлая","Тёмная")
    val accents=listOf("Морской","Фиолетовый","Зелёный")
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(15.dp)){
        Panel {
            SettingLine("Тема", stacked){Picker(themes[m.theme],themes){m.theme=it;m.rememberSettings()}}
            SettingLine("Акцент", stacked){Picker(accents[m.accent],accents){m.accent=it;m.rememberSettings()}}
            Line("Матовое стекло"){Switch(checked=m.glass,onCheckedChange={m.glass=it;m.rememberSettings()})}
        }
        Panel {
            SettingLine("Качество по умолчанию", stacked){Limit(m)}
            Note("Для подборок используется доступное качество в пределах выбранного разрешения.")
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                LabelIcon(R.drawable.ic_folder)
                Text("Папка загрузки", fontWeight = FontWeight.Medium)
            }
            Note("Видео · " + folders.current.name)
            Note("Аудио · " + folders.current.name + " / " + AUDIO_DIRECTORY)
            OutlinedButton(onClick = {
                pickerError = false
                try { folderPicker.launch(null) }
                catch (_: android.content.ActivityNotFoundException) { pickerError = true }
            }, enabled = !folders.selecting, modifier = Modifier.fillMaxWidth()) {
                Text(if (folders.selecting) "Проверяем папку…" else "Выбрать папку")
            }
            if (folders.current.tree.isNotEmpty()) {
                TextButton(onClick = { folders.reset() }, enabled = !folders.selecting) { Text("Вернуть «Загрузки / YouKach»") }
            }
            if (pickerError) Text("На устройстве нет приложения для выбора папки.", color = MaterialTheme.colorScheme.error)
            folders.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Note("Изменения действуют для новых загрузок. Задания в очереди сохранят прежнюю папку.")
        }
        Panel {
            var auto by remember { mutableStateOf(m.quickAuto) }
            Line("Быстрая отправка") {
                Switch(checked = auto, onCheckedChange = { auto = it; m.quickAuto = it })
            }
            Note("В меню «Поделиться» выберите «Скачать и отправить». При автозапуске файл сохранится в выбранном режиме видео или аудио. Получателя выбираете вы.")
        }
        Panel {
            Text("Поддерживаемые площадки", fontWeight = FontWeight.Medium)
            Note("YouTube, Instagram, RUTUBE, VK Видео, Mail.ru, Одноклассники, Яндекс Видео и Диск, Дзен, TikTok.")
            Note("Открытые каналы и плейлисты зависят от площадки. Если список не открывается, вставьте ссылку на отдельный ролик.")
        }
        Note("YouKach ${BuildConfig.VERSION_NAME} · MSS9LN\nyt-dlp ${Engine.VERSION} · FFmpeg · youtubedl-android 0.18.1")
        Note("Сохраняйте только материалы, на скачивание которых у вас есть разрешение.")
    }
}
