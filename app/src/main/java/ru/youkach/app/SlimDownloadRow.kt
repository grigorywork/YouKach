package ru.youkach.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Keep each touch target at least 48 dp high. No thumbnail extraction for this view. */
@Composable
internal fun SlimDownloadRow(
    queue: TransferQueue, task: Transfer, selecting: Boolean, marked: Boolean, modifier: Modifier,
    resume: () -> Unit
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val progress = taskProgress(queue, task)
    val color = when (task.stage) {
        Stage.FAILED -> colors.error
        Stage.FETCHING, Stage.PAUSED, Stage.SAVING -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val ready = task.stage == Stage.FINISHED
    val canSelect = selecting && !task.reserved
    val caption = when {
        ready -> videoDetails(task, 0, compact = true)
        progress != null -> listOfNotNull(progress.label, progress.speedLabel).joinToString(" · ")
        else -> task.status
    }
    Column(modifier.fillMaxWidth().background(if (marked) colors.primaryContainer else Color.Transparent)
        .semantics { stateDescription = task.status }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                canSelect -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Checkbox(checked = marked, onCheckedChange = null)
                }
                ready -> IconButton(onClick = { openVideo(context, task, false) }) {
                    Icon(Icons.Default.PlayArrow, task.openLabel, tint = colors.primary)
                }
                task.stage == Stage.PAUSED -> IconButton(onClick = resume) {
                    Icon(Icons.Default.PlayArrow, "Продолжить", tint = colors.primary)
                }
                task.stage == Stage.FETCHING || task.stage == Stage.WAIT -> IconButton(onClick = { queue.pause(task) }) {
                    Icon(painterResource(R.drawable.ic_pause), "Пауза", tint = colors.primary)
                }
                task.stage == Stage.SAVING -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_download), null, Modifier.size(20.dp), tint = colors.primary)
                }
                else -> IconButton(onClick = resume) {
                    Icon(Icons.Default.Refresh, if (task.partialBytes > 0) "Продолжить" else "Повторить",
                        Modifier.size(21.dp), tint = color)
                }
            }
            Column(Modifier.weight(1f).padding(vertical = 5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (task.isAudio) AudioMarker()
                    Text(task.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ConversionIndicator(progress)
                    Text(caption, color = color, maxLines = if (task.stage == Stage.FAILED || progress != null) 2 else 1,
                        overflow = TextOverflow.Ellipsis, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            if (ready && !selecting) IconButton(onClick = { openVideo(context, task, true) }) {
                Icon(Icons.Default.Share, task.shareLabel, Modifier.size(19.dp), tint = colors.primary)
            }
            if (task.reserved && task.stage != Stage.SAVING) {
                CancelDownload(queue, task) { cancel ->
                    IconButton(onClick = cancel) {
                        Icon(Icons.Default.Close, "Отменить загрузку", Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                    }
                }
            }
        }
        val bar = Modifier.fillMaxWidth().height(2.dp)
        when (task.stage) {
            Stage.FETCHING, Stage.SAVING -> TransferBar(progress, bar)
            Stage.PAUSED -> LinearProgressIndicator(progress = { pausedFraction(task) }, modifier = bar,
                color = colors.primary.copy(alpha = .65f), drawStopIndicator = {})
            else -> HorizontalDivider(color = colors.outlineVariant.copy(alpha = .6f))
        }
    }
}
