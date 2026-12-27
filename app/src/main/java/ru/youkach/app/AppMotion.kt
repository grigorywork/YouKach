package ru.youkach.app

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Settings retain their parent, including when a notification opens the library. */
internal enum class Route(val depth: Int) {
    HOME(0), DOWNLOADS(1), HOME_SETTINGS(2), DOWNLOAD_SETTINGS(2);

    val settings get() = this == HOME_SETTINGS || this == DOWNLOAD_SETTINGS

    fun openSettings() = when (this) {
        HOME, HOME_SETTINGS -> HOME_SETTINGS
        DOWNLOADS, DOWNLOAD_SETTINGS -> DOWNLOAD_SETTINGS
    }

    fun back() = if (this == DOWNLOAD_SETTINGS) DOWNLOADS else HOME

    fun from(previous: Route): Int = depth.compareTo(previous.depth)
}

internal const val REVEAL_MS = 160
internal const val RESIZE_MS = 210

/** Keep just the current, interactive tree. No outgoing rows, players or back handlers. */
internal class Entrance(private val direction: Int, val sign: Int) {
    val progress = Animatable(0f)
    var finished by mutableStateOf(false)
        private set

    suspend fun play() {
        val duration = if (direction > 0) 230 else 185
        progress.animateTo(1f, tween(duration, easing = LinearOutSlowInEasing))
        finished = true
    }
}

@Composable
internal fun rememberEntrance(route: Route): Entrance? {
    var previous by remember { mutableStateOf(route) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val motion = remember(route, rtl) {
        val direction = route.from(previous)
        if (direction == 0 || !ValueAnimator.areAnimatorsEnabled()) null else Entrance(direction, if (rtl) -direction else direction)
    }
    SideEffect { previous = route }
    if (motion == null || motion.finished) return null
    LaunchedEffect(motion) { motion.play() }
    return motion
}

internal fun Modifier.enterPage(motion: Entrance?, header: Boolean = false): Modifier {
    if (motion == null) return this
    // Read progress in the layer only. Lists are not remeasured on each frame.
    return graphicsLayer {
        val remaining = 1f - motion.progress.value
        val travel = if (header) 6.dp else 18.dp
        translationX = remaining * travel.toPx() * motion.sign
        alpha = 1f - remaining * if (header) .30f else .62f
    }
}

internal fun badgeCount(active: Int, previous: Int) =
    if (active > 0) active.coerceAtMost(100) else previous
