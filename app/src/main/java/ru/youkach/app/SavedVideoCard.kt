package ru.youkach.app

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
internal fun DownloadViewPicker(view: DownloadView, choose: (DownloadView) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val buttons = IconButtonDefaults.filledIconToggleButtonColors(
        checkedContainerColor = colors.primaryContainer, checkedContentColor = colors.primary,
        containerColor = Color.Transparent, contentColor = colors.onSurfaceVariant)
    Row(Modifier.background(colors.surface, CircleShape)) {
        FilledIconToggleButton(view == DownloadView.CARDS, { choose(DownloadView.CARDS) }, colors = buttons) {
            Icon(painterResource(R.drawable.ic_cards), "Крупные карточки", Modifier.size(21.dp))
        }
        FilledIconToggleButton(view == DownloadView.COMPACT, { choose(DownloadView.COMPACT) }, colors = buttons) {
            Icon(Icons.AutoMirrored.Filled.List, "Компактный список")
        }
        FilledIconToggleButton(view == DownloadView.LIST, { choose(DownloadView.LIST) }, colors = buttons) {
            Icon(painterResource(R.drawable.ic_slim_list), "Тонкий список", Modifier.size(21.dp))
        }
    }
}

@Composable
internal fun SavedVideoCard(
    task: Transfer, frames: VideoFrames, compact: Boolean, selecting: Boolean, marked: Boolean, modifier: Modifier
) {
    val context = LocalContext.current
    val info = rememberVideoFrame(task, frames)
    Panel(modifier.semantics { stateDescription = task.status }
        .animateContentSize(tween(RESIZE_MS)), marked = marked) {
        if (!compact) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val tint = if (MaterialTheme.colorScheme.surface.luminance() > .5f) Color(0xff7143bb) else Color(0xffc7a4ff)
                Icon(painterResource(R.drawable.ic_film), null, Modifier.size(23.dp), tint)
                Spacer(Modifier.width(10.dp))
                Title(task.title, Modifier.weight(1f), compact = false)
                if (selecting) Checkbox(checked = marked, onCheckedChange = null)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val share = if (compact) .49f else .54f
            Preview(info, Modifier.weight(share).aspectRatio(if (compact) 1.65f else 1.36f))
            Spacer(Modifier.width(if (compact) 10.dp else 12.dp))
            Column(Modifier.weight(1f - share), verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 10.dp)) {
                if (compact) Title(task.title, Modifier.fillMaxWidth(), compact = true)
                Text(videoDetails(task, info?.resolution ?: 0, compact),
                    fontSize = if (compact) 12.sp else 14.sp,
                    lineHeight = if (compact) 16.sp else 21.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!selecting) {
                    VideoActions { sharing -> openVideo(context, task, sharing) }
                } else if (compact) {
                    Checkbox(checked = marked, onCheckedChange = null)
                }
            }
        }
    }
}

@Composable
private fun Title(label: String, modifier: Modifier, compact: Boolean) {
    Text(label, modifier, maxLines = 2, overflow = TextOverflow.Ellipsis,
        fontWeight = FontWeight.Bold, fontSize = if (compact) 15.sp else 18.sp,
        lineHeight = if (compact) 18.sp else 23.sp)
}

@Composable
internal fun rememberVideoFrame(task: Transfer, frames: VideoFrames): VideoFrame? {
    val context = LocalContext.current
    var frame by remember(task.id, task.uri) { mutableStateOf(frames.cached(task)) }
    LaunchedEffect(task.id, task.uri) {
        if (frame == null) {
            // Let quickly scrolled rows leave composition before scheduling any media IO.
            delay(100)
            frame = frames.load(context.applicationContext, task)
        }
    }
    return frame
}

@Composable
internal fun Preview(frame: VideoFrame?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.clip(MaterialTheme.shapes.small).background(colors.primaryContainer),
        contentAlignment = Alignment.Center) {
        val bitmap = frame?.bitmap
        // A cached frame starts opaque. Only a late arriving frame needs the reveal.
        val opacity by animateFloatAsState(if (bitmap == null) 0f else 1f, tween(REVEAL_MS), label = "Кадр")
        if (bitmap == null) {
            Icon(painterResource(R.drawable.ic_video), null, Modifier.size(32.dp), tint = colors.primary)
        } else {
            Image(bitmap.asImageBitmap(), "Кадр из видео",
                Modifier.fillMaxSize().graphicsLayer { alpha = opacity }, contentScale = ContentScale.Crop)
        }
        if (frame != null && frame.seconds > 0) {
            Text(duration(frame.seconds), Modifier.align(Alignment.BottomEnd).padding(5.dp)
                .background(Color.Black.copy(alpha = .8f), RoundedCornerShape(5.dp))
                .padding(horizontal = 5.dp, vertical = 1.dp),
                color = Color.White, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
internal fun VideoActions(open: (Boolean) -> Unit) {
    val colors = IconButtonDefaults.filledIconButtonColors(
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.primary)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        FilledIconButton(onClick = { open(false) }, colors = colors) {
            Icon(Icons.Default.PlayArrow, "Открыть видео", Modifier.size(28.dp))
        }
        FilledIconButton(onClick = { open(true) }, colors = colors) {
            Icon(Icons.Default.Share, "Поделиться видео", Modifier.size(21.dp))
        }
    }
}
