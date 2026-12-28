package ru.youkach.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun taskProgress(queue: TransferQueue, task: Transfer): DownloadProgress? {
    if (task.stage != Stage.FETCHING) return null
    val counters = queue.progress.collectAsStateWithLifecycle()
    val current by remember(queue, task.id) { derivedStateOf { counters.value[task.id] } }
    return current
}

@Composable
internal fun TransferBar(progress: DownloadProgress?, modifier: Modifier = Modifier) {
    val percent = progress?.percent ?: -1
    if (percent >= 0) {
        val fraction by animateFloatAsState(percent / 100f, tween(REVEAL_MS, easing = LinearEasing), label = "Загружено")
        LinearProgressIndicator(progress = { fraction }, modifier = modifier.fillMaxWidth(), drawStopIndicator = {})
    } else LinearProgressIndicator(modifier.fillMaxWidth())
}

@Composable
internal fun ActiveVideos(queue: TransferQueue, active: List<Transfer>, start: (Transfer?) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    Column(Modifier.padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(onClickLabel = if (expanded) "Свернуть" else "Развернуть") { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically) {
            val title = when {
                active.all { it.stage == Stage.PAUSED } -> "На паузе"
                active.any { it.stage == Stage.PAUSED } -> "Загрузки и паузы"
                else -> "Скачиваются"
            }
            Text(title, Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                FoldArrow(expanded)
            }
        }
        AnimatedVisibility(expanded,
            enter = expandVertically(tween(RESIZE_MS)) + fadeIn(tween(REVEAL_MS)),
            exit = shrinkVertically(tween(REVEAL_MS)) + fadeOut(tween(115))) {
            Surface(shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.padding(horizontal = 13.dp)) {
                    active.forEachIndexed { index, task ->
                        if (index > 0) HorizontalDivider()
                        key(task.id) {
                            ActiveRow(task, taskProgress(queue, task)) {
                                if (task.stage == Stage.PAUSED) start(task) else queue.pause(task)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AudioMarker() {
    Icon(painterResource(R.drawable.ic_track), "Аудио", Modifier.size(16.dp),
        tint = MaterialTheme.colorScheme.primary)
    Spacer(Modifier.width(5.dp))
}

@Composable
private fun ActiveRow(task: Transfer, progress: DownloadProgress?, toggle: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (task.isAudio) AudioMarker()
            Text(task.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            progress?.speedLabel?.let {
                Text("↓ $it", Modifier.padding(start = 6.dp), color = MaterialTheme.colorScheme.primary,
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (task.stage != Stage.PAUSED) TransferBar(progress)
        Row(verticalAlignment = Alignment.CenterVertically) {
            ConversionIndicator(progress)
            Note(progress?.sizeLabel ?: task.status, Modifier.weight(1f))
            progress?.percent?.takeIf { it >= 0 }?.let { Note("$it%") }
            if (task.stage != Stage.SAVING) TextButton(onClick = toggle) {
                Text(if (task.stage == Stage.PAUSED) "Продолжить" else "Пауза")
            }
        }
    }
}
