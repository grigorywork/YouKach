package ru.youkach.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A deletion always refers to a snapshot. Later completions must not be included. */
private class Removal(val ids: Set<String>, val all: Boolean, val type: DownloadFilter, val files: Int = 0)

private val DownloadFilter.historyLabel
    get() = if (this == DownloadFilter.ALL) "Очистить историю" else "Очистить историю ${label.lowercase()}"

@Composable
private fun orderedRows(overview: QueueOverview, filter: DownloadFilter): List<Transfer>? {
    if (overview.jobs.size < 2048) return remember(overview, filter) { filter.ordered(overview.jobs) }
    // Never mix the old filter's selection with a new result. While a large page is
    // calculated, snapshotFlow keeps the newest snapshot instead of queuing every change.
    val latest by rememberUpdatedState(overview)
    var rows by remember(filter) { mutableStateOf<List<Transfer>?>(null, referentialEqualityPolicy()) }
    LaunchedEffect(filter) {
        snapshotFlow { latest }.collect { snapshot ->
            rows = withContext(Dispatchers.Default) { filter.ordered(snapshot.jobs) }
        }
    }
    return rows
}

@Composable
internal fun Downloads(m: ScreenModel, overview: QueueOverview, frames: VideoFrames, start: (Transfer?) -> Unit, scroll: LazyListState) {
    val queue = m.queue
    var filter by rememberSaveable { mutableStateOf(DownloadFilter.ALL) }
    val rows = orderedRows(overview, filter)
    val jobs = rows.orEmpty()
    val totalScanning by queue.scanning.collectAsStateWithLifecycle()
    val scanning = totalScanning > 0 && queue.hasFeeds(filter)
    val warning by queue.warning.collectAsStateWithLifecycle()
    val deleting by queue.removingFiles.collectAsStateWithLifecycle()
    val selected = remember(filter) { mutableStateMapOf<String, Unit>() }
    val selecting = selected.isNotEmpty()
    var removal by remember(filter) { mutableStateOf<Removal?>(null) }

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
                    val rows = jobs.filter { !it.reserved && it.id in selected }
                    val files = rows.filter { it.stage == Stage.FINISHED }
                    val type = when {
                        files.all { !it.isAudio } -> DownloadFilter.VIDEO
                        files.all { it.isAudio } -> DownloadFilter.AUDIO
                        else -> DownloadFilter.ALL
                    }
                    removal = Removal(rows.mapTo(hashSetOf()) { it.id }, all = false, type = type, files = files.size)
                })
        } else {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BoxWithConstraints(Modifier.weight(1f)) {
                    if (maxWidth.value >= 104 * LocalDensity.current.fontScale) {
                        Text("Загрузки", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    } else {
                        LabelIcon(R.drawable.ic_download, 23)
                    }
                }
                DownloadViewPicker(m.downloadView, m::chooseDownloadView)
                if (!deleting && (jobs.any { it.stage != Stage.SAVING } || scanning)) {
                    var expanded by remember { mutableStateOf(false) }
                    val scope = filter.label.lowercase()
                    Box {
                        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "Действия с загрузками") }
                        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                            if (jobs.any { it.stage == Stage.WAIT || it.stage == Stage.FETCHING }) {
                                DropdownMenuItem(text = { Text("Приостановить $scope") }, onClick = {
                                    expanded = false
                                    queue.pauseAll(filter)
                                })
                            }
                            if (jobs.any { it.stage == Stage.PAUSED }) {
                                DropdownMenuItem(text = { Text("Продолжить $scope") }, onClick = {
                                    expanded = false
                                    queue.resume(filter = filter)
                                })
                            }
                            if (jobs.any { it.stage == Stage.WAIT || it.stage == Stage.FETCHING } || scanning) {
                                DropdownMenuItem(text = { Text("Отменить $scope") }, onClick = {
                                    expanded = false
                                    queue.stopAll(filter)
                                })
                            } else if (jobs.any { !it.reserved }) {
                                DropdownMenuItem(text = { Text(filter.historyLabel) }, onClick = {
                                    expanded = false
                                    removal = Removal(historyIds(jobs), all = true, type = filter)
                                })
                            }
                        }
                    }
                }
            }
            DownloadFilters(filter) { next ->
                if (next != filter) {
                    filter = next
                    scroll.requestScrollToItem(0)
                }
            }
        }
        if (deleting) Note("Удаляем файлы…")
        if (scanning) Note("Добавляем файлы в очередь…")
        warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        // Preserve the saved list position while waiting for the first large snapshot.
        if (rows == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(if (m.downloadView == DownloadView.LIST) 0.dp else 11.dp)) {
            if (jobs.isEmpty()) item {
                Panel {
                    Text(when (filter) {
                        DownloadFilter.ALL -> "Загрузок пока нет"
                        DownloadFilter.VIDEO -> "Загрузок видео пока нет"
                        DownloadFilter.AUDIO -> "Загрузок аудио пока нет"
                    })
                    TextButton(onClick = { m.route = Route.HOME }) { Text("Добавить ссылку") }
                }
            }
            items(jobs, key = { it.id }) { task ->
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
private fun DownloadFilters(current: DownloadFilter, choose: (DownloadFilter) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)
        .background(colors.surfaceVariant.copy(alpha = .6f), CircleShape)
        .padding(3.dp).selectableGroup()) {
        DownloadFilter.entries.forEach { option ->
            val selected = option == current
            val background by animateColorAsState(
                if (selected) colors.primaryContainer else Color.Transparent,
                tween(REVEAL_MS), label = "Фильтр загрузок")
            Box(Modifier.weight(1f).heightIn(min = 32.dp).clip(CircleShape).background(background)
                .selectable(selected, role = Role.RadioButton, onClick = { choose(option) }),
                contentAlignment = Alignment.Center) {
                Text(option.label, style = MaterialTheme.typography.labelLarge,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant)
            }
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
                    Note("В первом случае файлы останутся на устройстве.")
                }
            },
            confirmButton = { TextButton(onClick = close) { Text("Отмена") } })
        return
    }
    val title = when {
        confirmFiles -> "Удалить ${if (request.type == DownloadFilter.ALL) "файлы" else request.type.label.lowercase()} с устройства?"
        request.all -> "${request.type.historyLabel}?"
        else -> "Удалить из списка?"
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Text(if (confirmFiles) "Будет удалено файлов — ${request.files}. Восстановить их через YouKach не получится."
                else "Записей к удалению — ${request.ids.size}. Файлы останутся на устройстве.")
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
            onClickLabel = if (selecting || !ready) null else task.openLabel,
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
            if (task.isAudio) AudioMarker()
            Text(task.title, Modifier.weight(1f), maxLines = 2,
                overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            if (selecting && !task.reserved) {
                Spacer(Modifier.width(10.dp))
                Checkbox(checked = marked, onCheckedChange = null)
            }
        }
        Note(listOfNotNull(platformName(task.url),
            if (!task.isAudio && task.selector != "auto" && task.quality > 0) "${task.quality}p" else null,
            task.ext.uppercase().takeIf { task.isAudio || task.selector != "auto" },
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
    Row(verticalAlignment = Alignment.CenterVertically) {
        ConversionIndicator(progress)
        Text(progress?.label ?: task.status, fontSize = 14.sp, color = color)
    }
    progress?.speedLabel?.let { Note("↓ $it") }
}

@Composable
internal fun ConversionIndicator(progress: DownloadProgress?) {
    if (progress == null || progress.conversion.isEmpty()) return
    CircularProgressIndicator(modifier = Modifier.size(13.dp).semantics {
        contentDescription = "Преобразование в " + progress.conversion
    }, strokeWidth = 1.5.dp)
    Spacer(Modifier.width(6.dp))
}
