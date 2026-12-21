package ru.youkach.app

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class Stage { WAIT, FETCHING, SAVING, FINISHED, FAILED, CANCELED }

data class Transfer(
    val url: String, val title: String, val selector: String, val quality: Int, val ext: String, val bytes: Long,
    val id: String = UUID.randomUUID().toString(), val stage: Stage = Stage.WAIT,
    val progress: Int = -1, val uri: String = "", val error: String = ""
) {
    val active get() = stage==Stage.WAIT || stage==Stage.FETCHING || stage==Stage.SAVING
    val status get() = when(stage) {
        Stage.WAIT -> "В очереди"
        Stage.FETCHING -> when(progress) {
            -2 -> "Объединяем дорожки…"
            -1 -> "Получаем видео…"
            else -> "Загрузка · $progress%"
        }
        Stage.SAVING -> "Сохраняем…"
        Stage.FINISHED -> "Сохранено в «Загрузки»"
        Stage.FAILED -> error
        Stage.CANCELED -> "Отменено"
    }
    fun json() = JSONObject().put("url",url).put("title",title).put("selector",selector).put("quality",quality)
        .put("ext",ext).put("bytes",bytes).put("id",id).put("stage",stage.name).put("uri",uri).put("error",error)

    companion object {
        fun restore(o: JSONObject): Transfer {
            val t = Transfer(o.getString("url"),o.getString("title"),o.getString("selector"),o.getInt("quality"),
                o.getString("ext"),o.getLong("bytes"),o.getString("id"), Stage.valueOf(o.getString("stage")),
                uri=o.optString("uri"),error=o.optString("error"))
            return if (t.active) t.copy(stage=Stage.FAILED,error="Загрузка прервана. Можно повторить.") else t
        }
    }
}

class YouKach : Application() {
    val queue by lazy { TransferQueue(this) }
}

class TransferQueue(private val app: Application) {
    private val db=TransferDatabase(app)
    private val storage=CoroutineScope(SupervisorJob()+Dispatchers.IO.limitedParallelism(1))
    private val state=MutableStateFlow<List<Transfer>>(emptyList())
    val items = state.asStateFlow()
    private val feeds=mutableSetOf<Catalog>()
    val scanning=MutableStateFlow(0)
    val warning=MutableStateFlow<String?>(null)
    val wake=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    init {
        storage.launch {
            val past=runCatching { db.load() }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) { state.value=state.value + past }
        }
    }
    private fun persist(list:List<Transfer>,delete:Boolean=false) {
        storage.launch {
            try { db.write(list,delete) }
            catch(_:Exception){ warning.value="Не удалось сохранить историю загрузок." }
        }
    }
    fun change(t:Transfer,persist:Boolean=true) {
        val list=state.value
        val ix=list.indexOfFirst { it.id==t.id }
        if(ix<0) return
        state.value=list.toMutableList().apply { set(ix,t) }
        if(persist) persist(listOf(t))
    }
    fun clear() {
        persist(state.value.filterNot { it.active },true)
        state.value=state.value.filter { it.active }
        warning.value=null
    }
    private fun add(tasks:List<Transfer>):List<Transfer> {
        val added=queueAdditions(state.value,tasks)
        if(added.isNotEmpty()){
            val ids=added.mapTo(hashSetOf()){it.id}
            state.value=added.asReversed()+state.value.filterNot { it.id in ids }
            persist(added)
            wake.trySend(Unit)
        }
        return added
    }
    fun start(tasks: List<Transfer>, feed:Catalog?=null,limit:Int=0):Boolean {
        val added=add(tasks)
        if(added.isEmpty() && feed==null) return false
        if(feed!=null && feed.state.value.loading){
            feeds.add(feed)
            scanning.value=feeds.size
            feed.follow({ more -> add(more.map { it.task(limit) }) }) { message ->
                if(message!=null) warning.value=message
                feeds.remove(feed)
                scanning.value=feeds.size
                wake.trySend(Unit)
            }
        }
        try {
            app.startForegroundService(Intent(app,TransferService::class.java))
        } catch (_:Exception) {
            feed?.stop()
            feeds.remove(feed)
            scanning.value=feeds.size
            added.forEach { change(it.copy(stage=Stage.FAILED,error="Не удалось начать загрузку. Откройте приложение и повторите.")) }
        }
        return true
    }

    fun stopFeeds() {
        feeds.forEach { it.stop() }
        feeds.clear()
        scanning.value=0
        wake.trySend(Unit)
    }
    fun stopAll() {
        stopFeeds()
        val stopped=state.value.filter { it.stage==Stage.WAIT }.map { it.copy(stage=Stage.CANCELED) }
        state.value=state.value.map { if(it.stage==Stage.WAIT) it.copy(stage=Stage.CANCELED) else it }
        persist(stopped)
        state.value.filter { it.stage==Stage.FETCHING }.forEach { cancel(it) }
        wake.trySend(Unit)
    }
    fun cancel(t: Transfer) {
        val current=state.value.find { it.id==t.id } ?: return
        when (current.stage) {
            Stage.WAIT -> change(current.copy(stage=Stage.CANCELED))
            Stage.FETCHING -> app.startService(TransferService.cancelIntent(app,t.id))
            else -> Unit
        }
    }
}

class TransferService : Service() {
    private val queue get() = (application as YouKach).queue
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var loop: Job? = null
    private val workers=mutableMapOf<String,Job>()
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var lastUpdate = 0L

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Загрузки",NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            val id=intent.getStringExtra("id")
            val t=queue.items.value.find { it.id==id }
            if (t?.stage==Stage.FETCHING) workers[id]?.cancel()
            if (loop==null) stopSelf()
            return START_NOT_STICKY
        }
        if (loop?.isActive==true) return START_NOT_STICKY
        startForeground(1,notice(null))
        loop=scope.launch {
            withContext(Dispatchers.IO) { File(cacheDir,"transfers").deleteRecursively() }
            while (isActive) {
                while(workers.size<2) {
                    val next=queue.items.value.lastOrNull { it.stage==Stage.WAIT } ?: break
                    queue.change(next.copy(stage=Stage.FETCHING),false)
                    val work=launch(start=CoroutineStart.LAZY) { process(next) }
                    workers[next.id]=work
                    work.invokeOnCompletion { workers.remove(next.id);queue.wake.trySend(Unit) }
                    work.start()
                }
                if(workers.isEmpty() && queue.scanning.value==0) break
                queue.wake.receive()
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private suspend fun process(task: Transfer) {
        val dir=File(cacheDir,"transfers/${task.id}")
        val active=task.copy(stage=Stage.FETCHING)
        queue.change(active)
        updateNotice(active)
        try {
            withContext(Dispatchers.IO) { check(dir.mkdirs() || dir.isDirectory) }
            val file=Engine.download(this,task,dir) { value ->
                scope.launch {
                    val current=queue.items.value.firstOrNull { it.id==task.id }
                    if(current?.stage==Stage.FETCHING && current.progress!=value) {
                        val change=active.copy(progress=value)
                        queue.change(change,false)
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(now-lastUpdate>650) { lastUpdate=now;updateNotice(change) }
                    }
                }
            }
            val saving=task.copy(stage=Stage.SAVING,ext=file.extension)
            queue.change(saving)
            updateNotice(saving)
            val (uri,bytes)=withContext(Dispatchers.IO) { saveVideo(this@TransferService,file,saving) }
            val done=saving.copy(stage=Stage.FINISHED,uri=uri.toString(),bytes=bytes)
            queue.change(done)
            updateNotice(done)
        } catch (e: CancellationException) {
            queue.change(task.copy(stage=Stage.CANCELED))
            throw e
        } catch (e: Exception) {
            val failed=task.copy(stage=Stage.FAILED,error=userError(e))
            queue.change(failed)
            updateNotice(failed)
        } finally {
            withContext(NonCancellable+Dispatchers.IO) { dir.deleteRecursively() }
        }
    }

    private fun updateNotice(t: Transfer) {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) {
            runCatching { manager.notify(if(t.active) 1 else t.id.hashCode(),notice(t)) }
        }
    }

    private fun notice(t: Transfer?): Notification {
        val open=Intent(this,MainActivity::class.java).putExtra("downloads",true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val flag=PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val b=NotificationCompat.Builder(this,CHANNEL)
            .setSmallIcon(R.drawable.ic_download).setContentTitle(t?.title ?: "YouKach")
            .setContentText(t?.status ?: "Подготовка загрузки…").setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(t?.active!=false).setAutoCancel(t?.active==false)
            .setContentIntent(PendingIntent.getActivity(this,0,open,flag))
        if (t?.stage==Stage.FETCHING) {
            b.setProgress(100,t.progress.coerceAtLeast(0),t.progress<0)
                .addAction(0,"Отменить",PendingIntent.getService(this,t.id.hashCode(),cancelIntent(this,t.id),flag))
        }
        return b.build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        queue.stopFeeds()
        queue.items.value.filter { it.active }.forEach { queue.change(it.copy(stage=Stage.FAILED,error="Android остановил фоновую загрузку. Повторите позже.")) }
        scope.cancel()
        stopSelf()
    }
    override fun onDestroy() { scope.cancel();super.onDestroy() }

    companion object {
        const val CHANNEL="video"
        const val STOP="ru.youkach.app.CANCEL"
        fun cancelIntent(c: Context,id: String) = Intent(c,TransferService::class.java).setAction(STOP).putExtra("id",id)
    }
}

internal fun queueAdditions(existing: List<Transfer>, tasks:List<Transfer>):List<Transfer> {
    val busy=existing.asSequence().filter { it.active }.mapTo(hashSetOf()) { it.url to it.selector }
    return tasks.filter { busy.add(it.url to it.selector) }
}

internal fun displayOrder(tasks:List<Transfer>):List<Transfer> = buildList(tasks.size) {
    // The database presents newest first. Show waiting jobs in execution order.
    tasks.filterTo(this) { it.stage==Stage.FETCHING || it.stage==Stage.SAVING }
    tasks.asReversed().filterTo(this) { it.stage==Stage.WAIT }
    tasks.filterTo(this) { !it.active }
}
