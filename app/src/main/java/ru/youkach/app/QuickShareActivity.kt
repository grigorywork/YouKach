package ru.youkach.app

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay

// Retain the request over a rotation. After process death never replay a sender's intent.
internal class QuickShareModel : ViewModel() {
    var prompt by mutableStateOf<QuickShare.Permission?>(null)
    var banner by mutableStateOf(BannerAccess.ENABLED)
    var state by mutableStateOf<QuickShare>(QuickShare.Problem("Откройте «Загрузки», чтобы проверить файл."))
}

class QuickShareActivity : ComponentActivity() {
    private val request by viewModels<QuickShareModel>()
    private val model by viewModels<ScreenModel>()
    private val access = registerForActivityResult(ActivityResultContracts.RequestPermission(), ::permissionResult)

    private fun permissionResult(allowed: Boolean) {
        val prompt = request.prompt ?: return
        request.prompt = null
        request.state = prompt.result(request.state, allowed)
    }

    override fun onResume() {
        super.onResume()
        if (request.state is QuickShare.Pending) request.banner = bannerAccess()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive(intent) else clearIntent()
        setContent { Style(model) { QuickScreen() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun clearIntent() = setIntent(Intent(this, QuickShareActivity::class.java))

    private fun receive(incoming: Intent) {
        // A new share detaches this screen from the previous request, never from the entire queue.
        request.state = QuickShare.receive(incoming.sharedLink(), model.quickAuto)
        clearIntent()
    }

    private fun enqueue(state: QuickShare.Prepare) {
        if (state.needsConfirmation(model.quickAuto)) {
            request.state = QuickShare.Confirm(state.url)
            return
        }
        val destination = model.folders.current.tree
        val permission = takeDownloadPermission(destination)
        if (permission != null) {
            val prompt = QuickShare.Permission(state, notifications = Build.VERSION.SDK_INT >= 33)
            request.prompt = prompt
            request.state = prompt
            try {
                access.launch(permission)
            } catch (_: RuntimeException) {
                permissionResult(false)
            }
            return
        }
        val task = state.task(model.downloadLimit, destination)
        request.state = when (model.queue.start(listOf(task))) {
            Submission.ADDED -> {
                request.banner = announceQuickDownload(task.id, task.isAudio)
                QuickShare.Pending(task.id)
            }
            Submission.DUPLICATE -> QuickShare.Problem("Этот ролик уже скачивается. Отправьте его из «Загрузок» после сохранения.")
            Submission.FAILED -> QuickShare.Problem("Не удалось начать загрузку. Попробуйте ещё раз.")
        }
    }

    @Composable
    private fun QuickScreen() {
        val state = request.state
        val pending = state as? QuickShare.Pending
        val jobs by model.queue.items.collectAsStateWithLifecycle()
        val file = pending?.let { job -> jobs.firstOrNull { it.id == job.id } }
        val resumed by lifecycle.currentStateAsState()
        val foreground = resumed == Lifecycle.State.RESUMED && LocalWindowInfo.current.isWindowFocused
        val prompting = request.prompt != null
        LaunchedEffect(foreground, state, file, prompting) {
            if (!foreground || prompting) return@LaunchedEffect
            if (state is QuickShare.Prepare && state.waitForCancel) delay(1500)
            if (isFinishing || request.state != state || !hasWindowFocus() ||
                lifecycle.currentState != Lifecycle.State.RESUMED) return@LaunchedEffect
            if (state is QuickShare.Prepare) enqueue(state)
            if (pending != null && file != null && pending.canOffer(file) &&
                model.queue.items.value.any { it == file }) {
                // Commit before starting the chooser. Resume, cancellation or rotation must not reopen it.
                request.state = pending.copy(offered = true)
                openVideo(this@QuickShareActivity, file, share = true)
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 540.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LabelIcon(R.drawable.ic_download, 24)
                        Text("Скачать и отправить", Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Bold)
                        IconButton({ finish() }) { Icon(Icons.Default.Close, "Закрыть") }
                    }
                    Panel(Modifier.animateContentSize(tween(RESIZE_MS))) {
                        when (state) {
                            is QuickShare.Confirm -> {
                                Text(platformName(state.url), fontWeight = FontWeight.Bold)
                                Line("Качество") { Limit(model) }
                                Text(if (model.audioMode) "Скачать аудио и открыть меню отправки?"
                                    else "Скачать один ролик и открыть меню отправки?")
                                Note("При автозапуске любая программа может передать ссылку для скачивания. Возможен расход трафика. Получателя всегда выбираете вы. Автозапуск отключается в настройках.")
                                Action("Включить и скачать") {
                                    model.quickAuto = true
                                    request.state = QuickShare.Prepare(state.url, false)
                                }
                                OutlinedButton({ request.state = QuickShare.Prepare(state.url, false) }, Modifier.fillMaxWidth()) {
                                    Text("Скачать один раз")
                                }
                            }
                            is QuickShare.Prepare -> {
                                Text(platformName(state.url), fontWeight = FontWeight.Bold)
                                Text("Начинаем загрузку…")
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                TextButton({ finish() }) { Text("Отмена") }
                            }
                            is QuickShare.Permission -> Text(if (state.notifications)
                                "Можно разрешить уведомления или продолжить без них."
                                else "Ожидаем разрешение на сохранение файла…")
                            is QuickShare.Problem -> Text(state.message)
                            is QuickShare.Pending -> FileProgress(file)
                        }
                    }
                    if (pending != null && file != null && request.banner != BannerAccess.ENABLED) {
                        BannerHint(request.banner)
                    }
                    if (state is QuickShare.Problem || pending != null && file?.active != true) {
                        TextButton(onClick = {
                            startActivity(Intent(this@QuickShareActivity, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                .putExtra("downloads", true))
                            finish()
                        }) { Text("Открыть загрузки") }
                    }
                }
            }
        }
    }

    @Composable
    private fun BannerHint(access: BannerAccess) {
        Panel {
            Note(when (access) {
                BannerAccess.APP_DISABLED -> "Уведомления выключены. Ход загрузки виден здесь."
                BannerAccess.CHANNEL_QUIET -> "Баннеры быстрой загрузки отключены в настройках Android."
                else -> "Android не смог показать уведомление. Ход загрузки виден здесь."
            })
            TextButton({ openBannerSettings(access) }) { Text("Настроить уведомления") }
        }
    }

    @Composable
    private fun FileProgress(file: Transfer?) {
        if (file == null) {
            Text("Файл удалён из списка загрузок.")
            return
        }
        Text(file.title, fontWeight = FontWeight.Bold)
        if (file.active) {
            Text("Видео добавлено в загрузки")
            val progress = taskProgress(model.queue, file)
            TransferBar(progress)
            Text(progress?.label ?: file.status)
            progress?.speedLabel?.let { Note("↓ $it") }
            Note("После сохранения откроется меню отправки. Если закрыть экран, файл останется в загрузках.")
            if (file.stage != Stage.SAVING) {
                TransferActions(model.queue, file) { model.queue.resume(file.id) }
            }
        } else {
            Text(file.status)
            if (file.stage == Stage.PAUSED) TransferActions(model.queue, file) { model.queue.resume(file.id) }
            if (file.stage == Stage.FINISHED) {
                Button({ openVideo(this@QuickShareActivity, file, true) }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Share, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Поделиться файлом")
                }
            }
        }
    }
}
