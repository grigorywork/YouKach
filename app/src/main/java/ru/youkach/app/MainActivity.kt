package ru.youkach.app

import android.app.Application
import android.content.*
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.edit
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
    var quickAuto: Boolean
        get() = pref.getBoolean("quick_share_auto", false)
        set(value) { pref.edit { putBoolean("quick_share_auto", value) } }

    var theme by mutableIntStateOf(pref.getInt("theme",0).coerceIn(0, 2))
    var accent by mutableIntStateOf(pref.getInt("accent",2).coerceIn(0, 2))
    var glass by mutableStateOf(pref.getBoolean("glass",true))
    var limit by mutableIntStateOf(pref.getInt("limit",0).takeIf { it in limits } ?: 0)
        private set
    var preferAudio by mutableStateOf(pref.getBoolean("audioMode", false))
        private set
    var mp3 by mutableStateOf(pref.getBoolean("mp3", false))
        private set
    // A sound-only link can force audio for this item without changing the next download.
    val audioMode get() = preferAudio || video?.options?.isEmpty() == true
    val downloadLimit get() = if (!audioMode) limit else if (mp3) AUDIO_MP3_LIMIT else AUDIO_LIMIT
    val audioLabel get() = if (mp3) "Аудио MP3" else "Аудио M4A"
    var official by mutableStateOf<String?>(null)
        private set
    private var videoChoice by mutableStateOf<Option?>(null)

    fun chooseVideoOption(selected: Option) {
        videoChoice = selected
        permissionRequest.inputChanged()
    }

    fun setFormat(value: Int) {
        preferAudio = isAudioLimit(value)
        if (preferAudio) mp3 = value == AUDIO_MP3_LIMIT
        else {
            limit = value
            videoChoice = null
        }
        permissionRequest.inputChanged()
        pref.edit {
            putBoolean("audioMode", preferAudio)
            putBoolean("mp3", mp3)
            putInt("limit", limit)
        }
    }

    fun chooseAudio(value: Boolean) {
        if (value == audioMode || video?.options?.isEmpty() == true) return
        preferAudio = value
        pref.edit { putBoolean("audioMode", value) }
        permissionRequest.inputChanged()
    }

    internal var downloadView by mutableStateOf(
        DownloadView.restore(pref.getString("downloadView", null), pref.getBoolean("compactDownloads", false))
    )
        private set
    internal fun chooseDownloadView(view: DownloadView) {
        if (downloadView == view) return
        downloadView = view
        pref.edit { putString("downloadView", view.name) }
    }
    internal var route by mutableStateOf(Route.HOME)
    internal val permissionRequest = DownloadPermission()
    var input by mutableStateOf("")
        private set
    private var parsed by mutableStateOf<Links.SupportedLink?>(null)
    val playlist: String? get() = parsed?.playlist
    val hasPlaylistChoice get() = parsed?.let { it.playlist != null && !Links.collection(it.canonical) } == true
    var showAllRecent by mutableStateOf(false)
    var video by mutableStateOf<Video?>(null)
    val option by derivedStateOf {
        video?.let { clip ->
            when {
                !audioMode -> videoChoice ?: clip.preferred(limit)
                clip.audio == null -> null
                else -> clip.preferred(downloadLimit)
            }
        }
    }
    var catalog by mutableStateOf<Catalog?>(null)
    var loading by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)
    var all by mutableStateOf(true)
    val exceptions=mutableStateMapOf<String,Boolean>()
    private var request:Job?=null

    // Engine.list, inspect and download initialize the runtime on the IO dispatcher.
    // Opening the library or receiving a share needs neither yt-dlp nor FFmpeg.
    fun rememberSettings() {
        pref.edit {
            putInt("theme", theme)
            putInt("accent", accent)
            putBoolean("glass", glass)
        }
    }
    fun edit(value: String) {
        val bounded = value.take(Links.INPUT_LIMIT)
        setInput(bounded, if (input == bounded) parsed else Links.firstSupported(bounded))
    }

    internal fun paste(link: Links.SupportedLink, checkNow: Boolean = false) {
        setInput(link.original, link)
        if (checkNow) inspectCurrent()
    }

    private fun setInput(value: String, link: Links.SupportedLink?) {
        permissionRequest.inputChanged()
        request?.cancel()
        catalog?.detach()
        catalog = null
        loading = false
        video = null
        problem = null
        videoChoice = null
        official = if (link == null || link.canonical.startsWith("https://music.yandex.ru/"))
            yandexMusicLink(value) else null
        input = value
        if (value.isNotBlank()) showAllRecent = false
        parsed = link
        exceptions.clear()
        all = true
    }

    fun open(value: String) {
        edit(value)
        inspectCurrent()
    }

    private fun inspectCurrent() {
        if (official != null) return
        val link = parsed?.canonical
        if(link==null){ problem="Вставьте ссылку на видео, плейлист или канал.";return }
        if(Links.collection(link)){
            catalog=Catalog(link).also { it.load(getApplication()) }
            return
        }
        loading=true
        request=viewModelScope.launch {
            try {
                video = Engine.inspect(getApplication(), link)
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
    private val share get()=this is ShareActivity
    private val permissions=registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val action = model.permissionRequest.consume() ?: return@registerForActivityResult
        if (allowed || Build.VERSION.SDK_INT >= 33) enqueue(action.retry)
        else toast("Нет доступа к папке загрузок.")
    }
    private fun toast(text:String) { Toast.makeText(this,text,Toast.LENGTH_SHORT).show() }
    private fun permit(retry: Transfer?) {
        if (model.permissionRequest.waiting) return
        val permission = takeDownloadPermission(model.folders.current.tree)
        if (permission != null) {
            model.permissionRequest.begin(retry)
            permissions.launch(permission)
        } else enqueue(retry)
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
                BackHandler(enabled = model.route != Route.HOME || (model.showAllRecent && model.input.isBlank())) {
                    if (model.route != Route.HOME) model.route = model.route.back()
                    else model.showAllRecent = false
                }
                Screen(model, share, { finish() }, ::permit)
            }
        }
    }

    private fun enqueue(retry: Transfer?) {
        if (retry == null) return submit()
        if (retry.stage == Stage.PAUSED) {
            reportSubmission(model.queue.resume(retry.id))
            return
        }
        if (model.queue.items.value.none { it.id == retry.id && !it.reserved }) return
        val task = retry.copy(stage = Stage.WAIT, error = "", folder = model.folders.current.tree)
        reportSubmission(model.queue.start(listOf(task)))
    }

    private fun submit(){
        val v=model.video
        val op=model.option
        val catalog=model.catalog
        val destination = model.folders.current.tree
        val allTasks=if(v!=null && op!=null) listOf(Transfer(v.url,v.title,op.selector,op.quality,op.ext,op.bytes,folder=destination))
        else catalog?.state?.value?.videos.orEmpty().filter { model.marked(it.url) }.map { it.task(model.downloadLimit, destination) }
        val follow=catalog?.takeIf { model.all && model.exceptions.isEmpty() && it.state.value.loading }
        if(allTasks.isEmpty())return
        if (!reportSubmission(model.queue.start(allTasks, follow, model.downloadLimit))) return
        model.edit("")
        if(share) { toast("Добавлено в загрузки");finish() }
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
            if (url == null) {
                model.edit("")
                model.problem = "В сообщении нет ссылки на поддерживаемое видео."
            } else model.paste(url)
            // A sender may suggest an address, but only the user may start the request.
            // Discard the original caption, ClipData and any unrelated extras.
            setIntent(Intent(this, ShareActivity::class.java))
        } else if (intent.getBooleanExtra("downloads", false)) {
            model.route = Route.DOWNLOADS
        }
    }
    override fun onNewIntent(intent:Intent) { super.onNewIntent(intent);setIntent(intent);route(intent) }
}
class ShareActivity:MainActivity()
