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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.lifecycle.*
import kotlinx.coroutines.*

class ScreenModel(app:Application): AndroidViewModel(app) {
    val queue=(app as YouKach).queue
    internal val folders = (app as YouKach).folders
    fun selectFolder(uri: android.net.Uri) {
        viewModelScope.launch { folders.select(uri) }
    }
    private val pref=app.getSharedPreferences("options",Context.MODE_PRIVATE)
    var theme by mutableIntStateOf(pref.getInt("theme",0).coerceIn(0, 2))
    var accent by mutableIntStateOf(pref.getInt("accent",0).coerceIn(0, 2))
    var glass by mutableStateOf(pref.getBoolean("glass",false))
    var limit by mutableIntStateOf(pref.getInt("limit",0).takeIf { it in limits } ?: 0)
    var page by mutableIntStateOf(0)
    var settings by mutableStateOf(false)
    var input by mutableStateOf("")
        private set
    var canonicalLink: String? = null
        private set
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
        input=value.take(Links.INPUT_LIMIT)
        val link=Links.extract(input)
        canonicalLink = link
        if(link!=null) mode=when { !Links.collection(link)->0;link.contains("/playlist?")->1;else->2 }
        exceptions.clear();all=true
    }
    fun open(value:String) {
        edit(value)
        val link=canonicalLink
        if(link==null){ problem="Нужна ссылка на ролик с поддерживаемой площадки или на плейлист либо канал YouTube.";return }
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
    private var sharedUrl by mutableStateOf<String?>(null)
    private val permissions=registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if(allowed || Build.VERSION.SDK_INT>=33) pending?.invoke()
        else toast("Нет доступа к папке загрузок.")
        pending=null
    }
    private fun toast(text:String) { Toast.makeText(this,text,Toast.LENGTH_SHORT).show() }
    private fun permit(run:()->Unit) {
        val permission=when {
            Build.VERSION.SDK_INT<29 && model.folders.current.tree.isEmpty() -> Manifest.permission.WRITE_EXTERNAL_STORAGE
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
                SideEffect {
                    androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                BackHandler(enabled=model.settings||model.page==1) {
                    if(model.settings)model.settings=false else model.page=0
                }
                val start: (Transfer?)->Unit = { retry ->
                    permit {
                        if (retry != null) {
                            val task = retry.copy(stage = Stage.WAIT, error = "", progress = -1, folder = model.folders.current.tree)
                            reportSubmission(model.queue.start(listOf(task)))
                        } else submit()
                    }
                }
                Screen(model, share, { finish() }, start)
                // Draw the share window before starting inspection.
                LaunchedEffect(sharedUrl) {
                    val link = sharedUrl ?: return@LaunchedEffect
                    withFrameNanos { }
                    if (model.input == link) model.open(link)
                    sharedUrl = null
                }
            }
        }
    }
    private fun submit(){
        val v=model.video
        val op=model.option
        val catalog=model.catalog
        val destination = model.folders.current.tree
        val allTasks=if(v!=null && op!=null) listOf(Transfer(v.url,v.title,op.selector,op.quality,op.ext,op.bytes,folder=destination))
        else catalog?.state?.value?.videos.orEmpty().filter { model.marked(it.url) }.map { it.task(model.limit, destination) }
        val follow=catalog?.takeIf { model.all && model.exceptions.isEmpty() && it.state.value.loading }
        if(allTasks.isEmpty())return
        if (!reportSubmission(model.queue.start(allTasks, follow, model.limit))) return
        model.edit("")
        if(share) { toast("Добавлено в загрузки");finish() } else model.page=1
    }
    private fun reportSubmission(result: Submission): Boolean {
        when (result) {
            Submission.DUPLICATE -> toast("Уже в очереди")
            Submission.FAILED -> toast("Не удалось начать загрузку. Повторите позже.")
            Submission.ADDED -> return true
        }
        return false
    }

    private fun route(intent:Intent) {
        if(share && intent.action==Intent.ACTION_SEND) {
            val url = intent.sharedLink()
            model.edit(url.orEmpty())
            if (url == null) model.problem = "В сообщении нет ссылки на поддерживаемое видео."
            // Receiving a VK link only fills the field. The user starts the request explicitly.
            sharedUrl = url?.takeUnless { model.canonicalLink?.let(::platformName) == "VK Видео" }
        } else if(intent.getBooleanExtra("downloads",false)){model.settings=false;model.page=1}
    }
    override fun onNewIntent(intent:Intent) { super.onNewIntent(intent);setIntent(intent);route(intent) }
}
class ShareActivity:MainActivity()
