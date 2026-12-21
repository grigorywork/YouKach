package ru.youkach.app

import android.Manifest
import android.app.Application
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*

class ScreenModel(app:Application): AndroidViewModel(app) {
    val queue=(app as YouKach).queue
    private val pref=app.getSharedPreferences("options",Context.MODE_PRIVATE)
    var theme by mutableIntStateOf(pref.getInt("theme",0))
    var accent by mutableIntStateOf(pref.getInt("accent",0))
    var glass by mutableStateOf(pref.getBoolean("glass",false))
    var limit by mutableIntStateOf(pref.getInt("limit",0))
    var page by mutableIntStateOf(0)
    var settings by mutableStateOf(false)
    var input by mutableStateOf("")
    var mode by mutableIntStateOf(0)
    var video by mutableStateOf<Video?>(null)
    var option by mutableStateOf<Option?>(null)
    var catalog by mutableStateOf<Catalog?>(null)
    var loading by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)
    var all by mutableStateOf(true)
    val exceptions=mutableStateMapOf<String,Boolean>()
    private var request:Job?=null
    init {
        viewModelScope.launch(Dispatchers.IO) { runCatching { Engine.warm(app) } }
    }
    fun rememberSettings() {
        pref.edit().putInt("theme",theme).putInt("accent",accent).putBoolean("glass",glass).putInt("limit",limit).apply()
    }
    fun edit(value:String) {
        request?.cancel()
        catalog?.detach()
        catalog=null;loading=false;video=null;problem=null;option=null
        input=value.take(8192)
        val link=Links.extract(input)
        if(link!=null) mode=when { !Links.collection(link)->0;link.contains("/playlist?")->1;else->2 }
        exceptions.clear();all=true
    }
    fun open(value:String) {
        edit(value)
        val link=Links.extract(input)
        if(link==null){ problem="Вставьте ссылку на видео, плейлист или канал YouTube либо на ролик Instagram.";return }
        if(Links.collection(link)){
            catalog=Catalog(link).also { it.load(getApplication()) }
            return
        }
        loading=true
        request=viewModelScope.launch {
            try {
                val v=Engine.inspect(getApplication(),link)
                video=v;option=v.preferred(limit)
            } catch(e:CancellationException){throw e}
            catch(e:Exception){problem=userError(e)}
            finally { if(isActive) loading=false }
        }
    }
    fun marked(url:String)=all xor (exceptions[url]==true)
    fun choose(url:String) { if(exceptions.remove(url)==null)exceptions[url]=true }
    fun selectAll(value:Boolean) { all=value;exceptions.clear() }
    override fun onCleared(){catalog?.detach()}
}

open class MainActivity: ComponentActivity() {
    private val model:ScreenModel by viewModels()
    private var pending:(()->Unit)?=null
    private val share get()=this is ShareActivity
    private val permissions=registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if(allowed || Build.VERSION.SDK_INT>=33) pending?.invoke()
        else toast("Нет доступа к папке загрузок.")
        pending=null
    }
    private fun toast(text:String) { Toast.makeText(this,text,Toast.LENGTH_SHORT).show() }
    private fun permit(run:()->Unit) {
        val permission=when {
            Build.VERSION.SDK_INT<29 -> Manifest.permission.WRITE_EXTERNAL_STORAGE
            Build.VERSION.SDK_INT>=33 -> Manifest.permission.POST_NOTIFICATIONS
            else -> null
        }
        if(permission!=null && checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED &&
            (Build.VERSION.SDK_INT<33 || !getPreferences(MODE_PRIVATE).getBoolean("asked",false))) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked",true).apply()
            pending=run
            permissions.launch(permission)
        } else run()
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if(savedInstanceState==null) route(intent)
        setContent {
            Style(model) {
                val view=LocalView.current
                val dark=MaterialTheme.colorScheme.background.luminance()<.5f
                SideEffect { androidx.core.view.WindowCompat.getInsetsController(window,view).isAppearanceLightStatusBars=!dark }
                BackHandler(enabled=model.settings||model.page==1) {
                    if(model.settings)model.settings=false else model.page=0
                }
                val start: (Transfer?)->Unit = { retry ->
                    permit {
                        if (retry!=null) model.queue.start(listOf(retry.copy(stage=Stage.WAIT,error="",progress=-1)))
                        else submit()
                    }
                }
                if(share){
                    Box(Modifier.fillMaxSize().clickable { finish() }.windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),contentAlignment=Alignment.BottomCenter){
                        Surface(shape=RoundedCornerShape(topStart=24.dp,topEnd=24.dp),color=MaterialTheme.colorScheme.background,modifier=Modifier.fillMaxWidth().fillMaxHeight(.85f).clickable(enabled=false){}) {
                            Screen(model,true,{finish()},start)
                        }
                    }
                } else Screen(model,false,{finish()},start)
            }
        }
    }
    private fun submit(){
        val v=model.video
        val op=model.option
        val catalog=model.catalog
        val allTasks=if(v!=null && op!=null) listOf(Transfer(v.url,v.title,op.selector,op.quality,op.ext,op.bytes))
        else catalog?.state?.value?.videos.orEmpty().filter { model.marked(it.url) }.map { it.task(model.limit) }
        val follow=catalog?.takeIf { model.all && model.exceptions.isEmpty() && it.state.value.loading }
        if(allTasks.isEmpty())return
        if(!model.queue.start(allTasks,follow,model.limit))toast("Уже в очереди")
        model.edit("")
        if(share) { toast("Добавлено в загрузки");finish() } else model.page=1
    }
    private fun route(intent:Intent) {
        if(share && intent.action==Intent.ACTION_SEND) {
            model.open(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
        } else if(intent.getBooleanExtra("downloads",false)){model.settings=false;model.page=1}
    }
    override fun onNewIntent(intent:Intent) { super.onNewIntent(intent);setIntent(intent);route(intent) }
}
class ShareActivity:MainActivity()

@Composable
fun Style(m:ScreenModel,content:@Composable ()->Unit){
    val dark=when(m.theme){1->false;2->true;else->isSystemInDarkTheme()}
    fun shade(a:Long,b:Long)=Color(if(dark)b else a)
    val ink=shade(0xff202235,0xfff0f1f8)
    val muted=shade(0xff62667d,0xffb2b6ca)
    val edge=shade(0xffdde0ea,0xff42465c)
    val paper=shade(0xfff5f6fa,0xff171923)
    val white=shade(0xffffffff,0xff222533)
    val accent=listOf(shade(0xff006782,0xff57ddfc),shade(0xff5542a4,0xffcebbff),shade(0xff16664e,0xff77e4c4))[m.accent]
    val colors=(if(dark) darkColorScheme() else lightColorScheme()).copy(primary=accent,onPrimary=shade(0xffffffff,0xff071d2b),
        primaryContainer=lerp(white,accent,.12f),onPrimaryContainer=accent,surface=white,background=paper,
        onBackground=ink,onSurface=ink,onSurfaceVariant=muted,outlineVariant=edge,outline=muted,
        surfaceContainer=white,surfaceContainerHigh=white,surfaceContainerLow=white)
    val shape=RoundedCornerShape(if(m.glass)22.dp else 11.dp)
    MaterialTheme(colorScheme=colors,shapes=Shapes(medium=shape,small=RoundedCornerShape(8.dp))) {
        CompositionLocalProvider(LocalContentColor provides colors.onBackground,content=content)
    }
}

@Composable
private fun Screen(m:ScreenModel,share:Boolean,close:()->Unit,start:(Transfer?)->Unit){
    val colors=MaterialTheme.colorScheme
    val jobs by m.queue.items.collectAsStateWithLifecycle()
    val busy=jobs.count { it.active }
    val bg=if(m.glass)Brush.linearGradient(listOf(lerp(colors.background,colors.primary,.18f),colors.background,lerp(colors.background,Color(0xff9951ee),.15f)))
        else Brush.linearGradient(listOf(colors.background,colors.background))
    Column(Modifier.fillMaxSize().background(bg).then(if(!share)Modifier.windowInsetsPadding(WindowInsets.safeDrawing).imePadding() else Modifier)
        .padding(horizontal=16.dp).widthIn(max=650.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min=64.dp),verticalAlignment=Alignment.CenterVertically) {
            if(m.settings)IconButton(onClick={m.settings=false}) { Icon(Icons.AutoMirrored.Filled.ArrowBack,"Назад") }
            else Image(painterResource(R.drawable.ic_logo),null,Modifier.size(33.dp))
            Text(if(m.settings)"Настройки" else "YouKach",Modifier.padding(start=9.dp).weight(1f),fontSize=22.sp,letterSpacing=(-.7).sp,fontWeight=FontWeight.Bold,color=colors.onBackground)
            if(share)IconButton(onClick=close){Icon(Icons.Default.Close,"Закрыть")}
            else if(!m.settings){
                TextButton(onClick={m.page=1-m.page}){Text(if(m.page==1)"К ссылке" else if(busy>0)"Загрузки ($busy)" else "Загрузки")}
                IconButton(onClick={m.settings=true}){Icon(Icons.Default.Settings,"Настройки")}
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()){
            when {
                m.settings->Settings(m)
                m.page==1->Downloads(m,jobs,start)
                else->Home(m,jobs,start)
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical=10.dp),horizontalArrangement=Arrangement.SpaceBetween){
            Note("Загрузки / YouKach");Note("MSS9LN")
        }
    }
}

@Composable fun Note(text:String,modifier:Modifier=Modifier)=Text(text,modifier,fontSize=12.sp,lineHeight=17.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
@Composable fun Panel(modifier:Modifier=Modifier,body:@Composable ColumnScope.()->Unit) {
    val c=MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(),color=c.surface.copy(alpha=.93f),shape=MaterialTheme.shapes.medium,border=BorderStroke(1.dp,c.outlineVariant)) {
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
    Picker(labels[limits.indexOf(m.limit)],labels){ m.limit=limits[it];m.rememberSettings() }
}
@Composable fun Line(name:String,body:@Composable ()->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(name,Modifier.weight(1f),fontWeight=FontWeight.Medium,fontSize=14.sp)
        body()
    }
}
@Composable fun Settings(m:ScreenModel){
    val themes=listOf("Системная","Светлая","Тёмная")
    val accents=listOf("Морской","Фиолетовый","Зелёный")
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(15.dp)){
        Panel {
            Line("Тема"){Picker(themes[m.theme],themes){m.theme=it;m.rememberSettings()}}
            Line("Акцент"){Picker(accents[m.accent],accents){m.accent=it;m.rememberSettings()}}
            Line("Матовое стекло"){Switch(checked=m.glass,onCheckedChange={m.glass=it;m.rememberSettings()})}
        }
        Panel {
            Line("Качество по умолчанию"){Limit(m)}
            Note("Для подборок используется доступное качество в пределах выбранного разрешения.")
            HorizontalDivider()
            Text("Загрузки / YouKach",fontWeight=FontWeight.Medium)
            Note("Файлы останутся на устройстве после очистки истории.")
        }
        Note("YouKach ${BuildConfig.VERSION_NAME} · MSS9LN\nyt-dlp ${Engine.VERSION} · FFmpeg · youtubedl-android 0.18.1")
        Note("Сохраняйте только видео, на скачивание которых у вас есть разрешение.")
    }
}
