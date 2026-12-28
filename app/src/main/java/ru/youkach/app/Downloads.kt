package ru.youkach.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** A deletion always refers to a snapshot. Later completions must not be included. */
private class Removal(val ids: Set<String>, val all: Boolean, val files: Int = 0)

@Composable
internal fun Downloads(m: ScreenModel, jobs: List<Transfer>, frames: VideoFrames, start: (Transfer?) -> Unit, scroll: LazyListState) {
    val queue = m.queue
    val scanning by queue.scanning.collectAsStateWithLifecycle()
    val warning by queue.warning.collectAsStateWithLifecycle()
    val deleting by queue.removingFiles.collectAsStateWithLifecycle()
    val sorted = remember(jobs) { displayOrder(jobs) }
    val selected = remember { mutableStateMapOf<String, Unit>() }
    val selecting = selected.isNotEmpty()
    var removal by remember { mutableStateOf<Removal?>(null) }

    fun toggle(id: String) {
        if (deleting) return
        if (selected.remove(id) == null) selected[id] = Unit
    }

    BackHandler(enabled = selecting && removal == null) { selected.clear() }
    LaunchedEffect(jobs) {
        if (selected.isNotEmpty()) selected.keys.retainAll(historyIds(jobs))
    }
    Column(Modifier.fillMaxSize()) {
        if (selecting) {
            SelectionBar(selected.size,
                close = { selected.clear() },
                selectAll = { jobs.forEach { if (!it.reserved) selected[it.id] = Unit } },
                delete = {
                    val ids = selected.keys.toSet()
                    val files = jobs.count { it.id in ids && it.stage == Stage.FINISHED }
                    removal = Removal(ids, all = false, files = files)
                })
        } else {
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                BoxWithConstraints(Modifier.weight(1f)) {
                    if (maxWidth.value >= 104 * LocalDensity.current.fontScale) {
                        Text("Загрузки", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    } else {
                        LabelIcon(R.drawable.ic_download, 23)
                    }
                }
                DownloadViewPicker(m.downloadView, m::chooseDownloadView)
                if (!deleting && (jobs.isNotEmpty() || scanning > 0)) {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "Действия с загрузками") }
                        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                            if (jobs.any { it.stage == Stage.WAIT || it.stage == Stage.FETCHING }) {
                                DropdownMenuItem(text = { Text("Приостановить все") }, onClick = {
                                    expanded = false
                                    queue.pauseAll()
                                })
                            }
                            if (jobs.any { it.stage == Stage.PAUSED }) {
                                DropdownMenuItem(text = { Text("Продолжить все") }, onClick = {
                                    expanded = false
                                    queue.resume()
                                })
                            }
                            if (jobs.any { it.active } || scanning > 0) {
                                DropdownMenuItem(text = { Text("Отменить все") }, onClick = {
                                    expanded = false
                                    queue.stopAll()
                                })
                            } else if (jobs.any { !it.reserved }) {
                                DropdownMenuItem(text = { Text("Очистить историю") }, onClick = {
                                    expanded = false
                                    removal = Removal(historyIds(jobs), all = true)
                                })
                            }
                        }
                    }
                }
            }
        }
        if (deleting) Note("Удаляем видео…")
        if (scanning > 0) Note("Добавляем ролики в очередь…")
        warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(if (m.downloadView == DownloadView.LIST) 0.dp else 11.dp)) {
            if (jobs.isEmpty()) item {
                Panel {
                    Text("Загрузок пока нет")
                    TextButton(onClick = { m.route = Route.HOME }) { Text("Добавить ссылку") }
                }
            }
            items(sorted, key = { it.id }) { task ->
                DownloadCard(queue, task, frames, m.downloadView, selecting, task.id in selected, { toggle(task.id) }, start)
            }
        }
    }
    removal?.let { request ->
        RemovalDialog(request, close = { removal = null }) { files ->
            frames.forget(request.ids)
            queue.removeHistory(request.ids, includeFiles = files)
            selected.clear()
            removal = null
        }
    }
}

@Composable
private fun RemovalDialog(request: Removal, close: () -> Unit, remove: (Boolean) -> Unit) {
    var confirmFiles by remember(request) { mutableStateOf(false) }
    val canDelete = request.files > 0 && !request.all
    if (canDelete && !confirmFiles) {
        AlertDialog(onDismissRequest = close,
            title = { Text("Выбрано ${request.ids.size}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledTonalButton(onClick = { remove(false) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Только из списка")
                    }
                    OutlinedButton(onClick = { confirmFiles = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Из списка и с устройства", color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                    }
                    Note("В первом случае видео останутся на устройстве.")
                }
            },
            confirmButton = { TextButton(onClick = close) { Text("Отмена") } })
        return
    }
    val title = when {
        confirmFiles -> "Удалить видео с устройства?"
        request.all -> "Очистить историю?"
        else -> "Удалить из списка?"
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Text(if (confirmFiles) "Будет удалено файлов — ${request.files}. Восстановить их через YouKach не получится."
                else "Записей к удалению — ${request.ids.size}. Видео останутся на устройстве.")
        },
        confirmButton = {
            TextButton(onClick = { remove(confirmFiles) }) {
                Text(if (request.all) "Очистить" else "Удалить", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Отмена") } }
    )
}

@Composable
private fun SelectionBar(count: Int, close: () -> Unit, selectAll: () -> Unit, delete: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = close) { Icon(Icons.Default.Close, "Снять выделение") }
        Text("Выбрано $count", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        TextButton(onClick = selectAll) { Text("Все") }
        IconButton(onClick = delete) {
            Icon(Icons.Default.Delete, "Удалить выбранное", tint = MaterialTheme.colorScheme.error)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadCard(
    queue: TransferQueue, task: Transfer, frames: VideoFrames, view: DownloadView,
    selecting: Boolean, marked: Boolean,
    toggle: () -> Unit, start: (Transfer?) -> Unit
) {
    val ctx = LocalContext.current
    val ready = task.stage == Stage.FINISHED
    val modifier = if (task.reserved) Modifier else Modifier
        .semantics { if (selecting) toggleableState = ToggleableState(marked) }
        .combinedClickable(
            role = if (selecting) Role.Checkbox else Role.Button,
            onLongClickLabel = if (marked) "Снять выделение" else "Выбрать",
            onLongClick = toggle,
            onClickLabel = if (selecting || !ready) null else "Открыть видео",
            onClick = { if (selecting || !ready) toggle() else openVideo(ctx, task, false) }
        )
    if (view == DownloadView.LIST) {
        SlimDownloadRow(queue, task, selecting, marked, modifier) { start(task) }
        return
    }
    if (ready) {
        SavedVideoCard(task, frames, view == DownloadView.COMPACT, selecting, marked, modifier)
        return
    }
    Panel(modifier, marked = marked) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(task.title, Modifier.weight(1f), maxLines = 2,
                overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            if (selecting && !task.reserved) {
                Spacer(Modifier.width(10.dp))
                Checkbox(checked = marked, onCheckedChange = null)
            }
        }
        Note(listOfNotNull(platformName(task.url),
            if (task.selector != "auto" && task.quality > 0) "${task.quality}p" else null,
            task.ext.uppercase().takeIf { task.selector != "auto" },
            task.bytes.takeIf { it > 0 && task.stage != Stage.FETCHING && task.stage != Stage.PAUSED }?.let {
                "≈ " + byteLabel(it)
            }).joinToString(" · "))
        DownloadStatus(queue, task)
        if (!selecting || task.reserved) {
            when (task.stage) {
                Stage.FAILED, Stage.CANCELED -> TextButton(onClick = { start(task) }) {
                    Text(if (task.partialBytes > 0) "Продолжить" else "Повторить")
                }
                Stage.FETCHING, Stage.WAIT, Stage.PAUSED -> TransferActions(queue, task) { start(task) }
                Stage.SAVING, Stage.FINISHED -> Unit
            }
        }
    }
}

@Composable
internal fun TransferActions(queue: TransferQueue, task: Transfer, resume: () -> Unit) {
    val paused = task.stage == Stage.PAUSED
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { if (paused) resume() else queue.pause(task) }) {
            Text(if (paused) "Продолжить" else "Пауза")
        }
        CancelDownload(queue, task) { cancel ->
            TextButton(onClick = cancel) { Text("Отменить") }
        }
    }
}

@Composable
internal fun CancelDownload(queue: TransferQueue, task: Transfer, button: @Composable (() -> Unit) -> Unit) {
    var confirm by remember(task.id, task.stage) { mutableStateOf(false) }
    button {
        if (task.partialBytes > 0 || task.stage == Stage.FETCHING) confirm = true else queue.cancel(task)
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Отменить загрузку?") },
        text = { Text("Скачанная часть будет удалена. Чтобы вернуться к загрузке позже, оставьте её на паузе.") },
        confirmButton = { TextButton({ confirm = false; queue.cancel(task) }) { Text("Удалить часть") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Назад") } })
}

@Composable
private fun DownloadStatus(queue: TransferQueue, task: Transfer) {
    val progress = taskProgress(queue, task)
    if (task.stage == Stage.FETCHING || task.stage == Stage.SAVING) {
        TransferBar(progress)
    }
    val color = if (task.stage == Stage.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Text(progress?.label ?: task.status, fontSize = 14.sp, color = color)
    progress?.speedLabel?.let { Note("↓ $it") }
}
