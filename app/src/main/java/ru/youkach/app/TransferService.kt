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

class TransferService : Service() {
    private val queue get() = (application as YouKach).queue
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var loop: Job? = null
    private val workers=mutableMapOf<String,Job>()
    private val discarding = mutableSetOf<String>()
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var lastUpdate = 0L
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
                    if (loop?.isActive != true) stopSelfResult(startId)
                } else manager.cancel(2)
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
                        if (now - lastUpdate > 650 || value.merging) {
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
            val cancelled = task.id in discarding
            val interrupted = e is CancellationException || !currentCoroutineContext().isActive
            discard = cancelled
            // Keep the entire commit alive, including the return from IO to Main.
            // Switching back into a cancelled worker would drop the result of the size check.
            withContext(NonCancellable) {
                val count = if (cancelled) 0L else withContext(Dispatchers.IO) { Resume.bytes(dir) }
                val total = queue.progress.value[task.id]?.total?.takeIf { it > 0 } ?: task.bytes
                val state = when {
                    cancelled -> Stage.CANCELED
                    interrupted -> Stage.PAUSED
                    else -> Stage.FAILED
                }
                val latest = queue.items.value.find { it.id == task.id }
                if (latest?.stage == Stage.FETCHING || latest?.stage == Stage.SAVING) {
                    val stopped = task.copy(stage = state, bytes = total, partialBytes = count,
                        error = if (state == Stage.FAILED) userError(e) else "")
                    queue.change(stopped)
                    queue.awaitWrites()
                    if (!cancelled) updateNotice(stopped)
                }
            }
            if (e is CancellationException) throw e
        } finally {
            receiving = false
            queue.report(task.id, null)
            if (discard) withContext(NonCancellable+Dispatchers.IO) { dir.deleteRecursively() }
        }
    }

    private fun updateNotice(t: Transfer) {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) {
            runCatching { manager.notify(if (t.active) 1 else 2, notice(t)) }
        }
    }

    private fun notice(t: Transfer?): Notification {
        val open=Intent(this,MainActivity::class.java).putExtra("downloads",true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val flag=PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val progress = t?.let { queue.progress.value[it.id] }
        val text = progress?.label ?: t?.status ?: "Подготовка загрузки…"
        val b=NotificationCompat.Builder(this,CHANNEL)
            .setPublicVersion(redacted)
            .setSmallIcon(R.drawable.ic_download).setContentTitle(t?.title ?: "YouKach")
            .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(t?.active!=false).setAutoCancel(t?.active==false)
            .setContentIntent(PendingIntent.getActivity(this,0,open,flag))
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
        private const val PAUSE="ru.youkach.app.PAUSE"
        private const val RESUME="ru.youkach.app.RESUME"
        const val STOP="ru.youkach.app.CANCEL"
        fun cancelIntent(c: Context,id: String) = Intent(c,TransferService::class.java).setAction(STOP).putExtra("id",id)
    }
}
