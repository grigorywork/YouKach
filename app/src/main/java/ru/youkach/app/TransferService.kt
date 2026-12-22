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
import java.io.File

class TransferService : Service() {
    private val queue get() = (application as YouKach).queue
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var loop: Job? = null
    private val workers=mutableMapOf<String,Job>()
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var lastUpdate = 0L
    private val redacted by lazy {
        NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_download)
            .setContentTitle("YouKach").setContentText("Загрузки").build()
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        queue.cancelDownload = { id -> workers[id]?.cancel() }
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
                    val next = nextPending(queue.items.value, workers.keys) ?: break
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
        // The working path is independent of every field read from history.
        val dir = File(File(cacheDir, "transfers"), java.util.UUID.randomUUID().toString())
        val active=task.copy(stage=Stage.FETCHING)
        queue.change(active)
        updateNotice(active)
        var receiving = true
        try {
            withContext(Dispatchers.IO) { check(dir.mkdirs() || dir.isDirectory) }
            val owner = currentCoroutineContext().job
            val file = (application as YouKach).download(task, dir) { value ->
                scope.launch {
                    if (receiving && owner.isActive && workers[task.id] === owner && queue.report(task.id, value)) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastUpdate > 650 || value.merging) {
                            lastUpdate = now
                            updateNotice(active)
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
                val done = saving.copy(stage=Stage.FINISHED, uri=uri.toString(), bytes=bytes)
                queue.change(done)
                updateNotice(done)
            }
        } catch (e: CancellationException) {
            if (queue.items.value.any { it.id == task.id && it.stage == Stage.FETCHING }) {
                queue.change(task.copy(stage = Stage.CANCELED))
            }
            throw e
        } catch (e: Exception) {
            val failed=task.copy(stage=Stage.FAILED,error=userError(e))
            queue.change(failed)
            updateNotice(failed)
        } finally {
            receiving = false
            queue.report(task.id, null)
            withContext(NonCancellable+Dispatchers.IO) { dir.deleteRecursively() }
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
                .addAction(0,"Отменить",PendingIntent.getService(this,t.id.hashCode(),cancelIntent(this,t.id),flag))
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
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL="video"
        const val STOP="ru.youkach.app.CANCEL"
        fun cancelIntent(c: Context,id: String) = Intent(c,TransferService::class.java).setAction(STOP).putExtra("id",id)
    }
}
