package ru.youkach.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Keep the full history lazy. Only the compact preview is measured as a group.
internal fun LazyListScope.recentSection(
    videos: List<Transfer>, frames: VideoFrames, expanded: Boolean, toggle: () -> Unit
) {
    if (videos.isEmpty()) {
        item(key = "empty") {
            Note("Можно отправить ссылку прямо из приложения через «Поделиться» → YouKach.",
                Modifier.padding(horizontal = 7.dp, vertical = 5.dp))
        }
        return
    }
    item(key = "recent-header") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LabelIcon(R.drawable.ic_recent, 20)
            Text("Недавние", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = toggle) {
                Text(if (expanded) "Свернуть" else "Все")
                FoldArrow(expanded)
            }
        }
    }
    // Keep the first rows and their decoded frames mounted as the rest expand.
    val shown = minOf(videos.size, RECENT_LIMIT)
    item(key = "recent-group") {
        Surface(Modifier.animateItem(), shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface.copy(alpha = .92f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column {
                for (index in 0 until shown) {
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 8.dp))
                    val video = videos[index]
                    key(video.id) { RecentRow(video, frames) }
                }
            }
        }
    }
    if (expanded && videos.size > shown) {
        items(videos.subList(shown, videos.size), key = { "recent-${it.id}" }) { video ->
            Surface(Modifier.animateItem(fadeInSpec = tween(REVEAL_MS),
                placementSpec = tween(RESIZE_MS), fadeOutSpec = tween(120)), shape = MaterialTheme.shapes.medium) {
                RecentRow(video, frames)
            }
        }
    }
}

@Composable
internal fun FoldArrow(expanded: Boolean) {
    val angle by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "Поворот стрелки")
    Icon(Icons.Default.KeyboardArrowDown, null, Modifier.graphicsLayer { rotationZ = angle })
}

@Composable
private fun RecentRow(task: Transfer, frames: VideoFrames) {
    val context = LocalContext.current
    val frame = rememberVideoFrame(task, frames)
    val open = { share: Boolean -> openVideo(context, task, share) }
    BoxWithConstraints(Modifier.fillMaxWidth().clickable(onClickLabel = task.openLabel) { open(false) }
        .padding(horizontal = 8.dp, vertical = 6.dp)) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val stack = maxWidth < 295.dp * scale
        val preview = (maxWidth * .30f).coerceIn(80.dp, 136.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Preview(task, frame, Modifier.width(preview).aspectRatio(1.82f))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(task.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val size = task.bytes.takeIf { it > 0 }?.let { " · " + byteLabel(it) }.orEmpty()
                Note(platformName(task.url) + (if (task.isAudio) " · ${task.ext.uppercase()}" else "") + size)
                if (stack) VideoActions(task, open)
            }
            if (!stack) VideoActions(task, open)
        }
    }
}
