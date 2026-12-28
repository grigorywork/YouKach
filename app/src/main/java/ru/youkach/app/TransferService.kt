package ru.youkach.app

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*

class TransferService : Service() {
    private val queue get() = (application as YouKach).queue
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var loop: Job? = null
    private val workers=mutableMapOf<String,Job>()
    private val discarding = mutableSetOf<String>()
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var lastUpdate = 0L
    private var foregroundId: String? = null
    private val redacted by lazy {
        NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_download)
            .setContentTitle("YouKach").setContentText("Загрузки").build()
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        queue.cancelDownload = { id -> workers[id]?.let { discarding.add(id); it.cancel() } }
        queue.pauseDownload = { id -> workers[id]?.cancel() }
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Загрузки",NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == RESUME) {
            val id = intent.getStringExtra("id")
            scope.launch {
                queue.loaded.await()
                if (id == null || queue.resume(id) != Submission.ADDED) {
                    if (id != null && queue.items.value.none { it.id == id && it.stage == Stage.PAUSED }) {
                        dismissPause(this@TransferService, id)
                    }
                    if (loop?.isActive != true) stopSelfResult(startId)
                }
            }
            return START_NOT_STICKY
        }
        if (intent?.action == STOP || intent?.action == PAUSE) {
            val id=intent.getStringExtra("id")
            val t=queue.items.value.find { it.id==id }
            if (t?.stage==Stage.FETCHING) { if (intent.action == PAUSE) queue.pause(t) else queue.cancel(t) }
            if (loop==null) stopSelf()
            return START_NOT_STICKY
        }
        if (loop?.isActive==true) return START_NOT_STICKY
        startForeground(1,notice(null))
        loop=scope.launch {
            queue.loaded.await()
            while (isActive) {
                while(workers.size<2) {
                    val next = nextPending(queue.items.value, workers.keys) ?: break
                    val active = next.copy(stage = Stage.FETCHING)
                    queue.change(active)
                    val work = launch(start = CoroutineStart.LAZY) { process(active) }
                    workers[next.id]=work
                    work.invokeOnCompletion {
                        workers.remove(next.id)
                        discarding.remove(next.id)
                        queue.finishPause(next.id)
                        queue.wake.trySend(Unit)
                    }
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
        val dir = partialFolder(application, task.id)
        var discard = false
        updateNotice(task)
        var receiving = true
        try {
            queue.prepare(task.id)
            val owner = currentCoroutineContext().job
            val file = (application as YouKach).download(task, dir) { value ->
                scope.launch {
                    if (receiving && owner.isActive && workers[task.id] === owner && queue.report(task.id, value)) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (foregroundId == task.id && (now - lastUpdate > 650 || value.merging || value.conversion.isNotEmpty())) {
                            lastUpdate = now
                            updateNotice(task)
                        }
                    }
                }
            }
            receiving = false
            queue.report(task.id, null)
            val saving=task.copy(stage=Stage.SAVING,ext=file.extension)
            queue.change(saving)
            updateNotice(saving)
            // Once publication starts, commit its URI even if Android requests shutdown.
            withContext(NonCancellable) {
                val (uri, bytes) = withContext(Dispatchers.IO) { saveVideo(this@TransferService, file, saving) }
                val done = saving.copy(stage=Stage.FINISHED, uri=uri.toString(), bytes=bytes, partialBytes=0)
                discard = true
                queue.change(done)
                updateNotice(done)
            }
        } catch (e: Exception) {
            receiving = false
            val interrupted = e is CancellationException || !currentCoroutineContext().isActive
            // Keep the entire commit alive, including the return from IO to Main.
            // Switching back into a cancelled worker would drop the result of the size check.
            withContext(NonCancellable) {
                val count = if (task.id in discarding) 0L else withContext(Dispatchers.IO) { Resume.bytes(dir) }
                // A user can still cancel or resume all while the IO dispatcher is measuring.
                discard = task.id in discarding
                val restart = queue.finishPause(task.id) && scope.isActive
                val total = queue.progress.value[task.id]?.total?.takeIf { it > 0 } ?: task.bytes
                val state = when {
                    discard -> Stage.CANCELED
                    interrupted && restart -> Stage.WAIT
                    interrupted -> Stage.PAUSED
                    else -> Stage.FAILED
                }
                val latest = queue.items.value.find { it.id == task.id }
                // Android's timeout marks the queue paused before the worker closes the file.
                if (latest?.stage == Stage.FETCHING || latest?.stage == Stage.SAVING ||
                    (interrupted && latest?.stage == Stage.PAUSED)) {
                    val stopped = task.copy(stage = state, bytes = total, partialBytes = if (discard) 0L else count,
                        error = if (state == Stage.FAILED) userError(e) else "")
                    queue.report(task.id, null)
                    queue.change(stopped)
                    releaseForeground(task.id)
                    queue.awaitWrites()
                    if (!discard && !stopped.active && queue.items.value.any { it == stopped }) updateNotice(stopped)
                }
            }
            if (e is CancellationException) throw e
        } finally {
            receiving = false
            queue.report(task.id, null)
            releaseForeground(task.id)
            if (discard) withContext(NonCancellable+Dispatchers.IO) { dir.deleteRecursively() }
        }
    }

    // Keep pause and cancel pointed at one stable job while both workers report progress.
    private fun releaseForeground(id: String) {
        if (foregroundId != id) return
        foregroundId = null
        val next = queue.items.value.firstOrNull {
            it.id != id && (it.stage == Stage.FETCHING || it.stage == Stage.SAVING)
        }
        if (next != null || queue.scanning.value > 0) updateNotice(next)
    }

    private fun updateNotice(t: Transfer?) {
        if (t?.active == true) {
            if (foregroundId != null && t.id != foregroundId) return
            foregroundId = t.id
        }
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) {
            runCatching {
                when {
                    t == null || t.active -> manager.notify(1, notice(t))
                    t.stage == Stage.PAUSED -> manager.notify(t.id, PAUSED_NOTICE, notice(t))
                    else -> manager.notify(2, notice(t))
                }
            }
        }
    }

    private fun notice(t: Transfer?): Notification {
        val open=Intent(this,MainActivity::class.java).putExtra("downloads",true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val flag=PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val progress = t?.takeIf { it.stage == Stage.FETCHING }?.let { queue.progress.value[it.id] }
        val text = progress?.label ?: t?.status ?: "Подготовка загрузки…"
        val b=NotificationCompat.Builder(this,CHANNEL)
            .setPublicVersion(redacted)
            .setSmallIcon(R.drawable.ic_download).setContentTitle(t?.title ?: "YouKach")
            .setSubText(t?.let { if (it.isAudio) "Аудио" else "Видео" })
            .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(t?.active!=false).setAutoCancel(t?.active==false)
            .setContentIntent(PendingIntent.getActivity(this,0,open,flag))
        if (t?.active != false) b.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (t?.stage==Stage.FETCHING) {
            val percent = progress?.percent ?: -1
            b.setProgress(100, percent.coerceAtLeast(0), percent < 0)
                .addAction(0,"Пауза",PendingIntent.getService(this,t.id.hashCode(),cancelIntent(this,t.id).setAction(PAUSE),flag))
                .addAction(0,"Отменить",PendingIntent.getService(this,t.id.hashCode(),cancelIntent(this,t.id),flag))
        }
        if (t?.stage == Stage.PAUSED) {
            b.addAction(0,"Продолжить",PendingIntent.getService(this,t.id.hashCode(),cancelIntent(this,t.id).setAction(RESUME),flag))
        }
        return b.build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        queue.interrupt()
        scope.cancel()
        stopSelf()
    }
    override fun onDestroy() {
        queue.cancelDownload = null
        queue.pauseDownload = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL="video"
        private const val PAUSED_NOTICE = 4
        private const val PAUSE="ru.youkach.app.PAUSE"
        private const val RESUME="ru.youkach.app.RESUME"
        const val STOP="ru.youkach.app.CANCEL"
        // Extras alone do not distinguish PendingIntents for two IDs with the same hash.
        fun cancelIntent(c: Context,id: String) = Intent(c,TransferService::class.java)
            .setAction(STOP).setData(Uri.fromParts("youkach", id, null)).putExtra("id",id)

        internal fun dismissPause(context: Context, id: String?, resumed: List<Transfer>? = null) {
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (id != null) manager.cancel(id, PAUSED_NOTICE)
                else {
                    // Bound binder traffic by visible notices, never by playlist length.
                    val tags = manager.activeNotifications.asSequence().filter { it.id == PAUSED_NOTICE }
                        .mapNotNull { it.tag }.toMutableSet()
                    if (resumed == null) tags.forEach { manager.cancel(it, PAUSED_NOTICE) }
                    else for (task in resumed) {
                        if (tags.isEmpty()) break
                        if (tags.remove(task.id)) manager.cancel(task.id, PAUSED_NOTICE)
                    }
                }
            }
        }
    }
}
