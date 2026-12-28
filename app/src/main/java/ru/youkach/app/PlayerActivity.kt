package ru.youkach.app

import android.animation.ValueAnimator
import android.content.Intent
import android.os.Build
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.doOnPreDraw
import androidx.media3.common.util.Log
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerControlView
import androidx.media3.ui.PlayerView

/** Private screen for a finished download. Only the local content resolver can supply bytes. */
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    internal var player by mutableStateOf<ExoPlayer?>(null)
        private set
    internal var problem by mutableStateOf<String?>(null)
        private set
    private var position = 0L
    private var autoplay = true
    private lateinit var source: Uri
    private val audio get() = isAudioMime(intent.type)
    internal companion object {
        const val EXTRA_DOCUMENT = "ru.youkach.app.document"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34 && ValueAnimator.areAnimatorsEnabled()) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.player_underlay, R.anim.player_exit)
        }
        // Activity launch diagnostics may include Intent.data. Keep the document in private extras.
        if (!BuildConfig.DEBUG) Log.setLogLevel(Log.LOG_LEVEL_OFF)
        val file = intent.getStringExtra(EXTRA_DOCUMENT)?.toUri()
        if (file == null || file.scheme != "content" || file.authority.isNullOrBlank()) {
            finish()
            return
        }
        source = file
        position = savedInstanceState?.getLong("position") ?: 0L
        autoplay = savedInstanceState?.getBoolean("autoplay", true) ?: true
        enableEdgeToEdge()
        val title = intent.getStringExtra(Intent.EXTRA_TITLE).orEmpty().ifBlank { if (audio) "Аудио" else "Видео" }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xff57ddfc))) {
                Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
                    Row(Modifier.fillMaxWidth().padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { finish() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад", tint = Color.White)
                        }
                        Text(title, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (audio) Text(if (intent.type == MP3_MIME) "MP3" else "M4A",
                            Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelLarge)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val message = problem
                        if (message == null && audio) {
                            AudioControls()
                        } else if (message == null) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { PlayerView(it).apply {
                                    setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                                    setShowNextButton(false)
                                    setShowPreviousButton(false)
                                    setShowSubtitleButton(false)
                                } },
                                update = { view ->
                                    val current = player
                                    if (view.player !== current) {
                                        view.player = current
                                        // A very short clip can otherwise end during first composition.
                                        if (current != null) view.doOnPreDraw {
                                            if (player === current && view.player === current) current.prepare()
                                        }
                                    }
                                },
                                onRelease = { it.player = null }
                            )
                        } else Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(message, color = Color.White)
                            Spacer(Modifier.height(12.dp))
                            Button(onClick = { prepareLocal() }) { Text("Повторить") }
                        }
                    }
                    TextButton(onClick = { externalVideo(this@PlayerActivity, source, intent.type, false) },
                        modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text("Открыть в другом плеере")
                    }
                }
            }
        }
    }

    // Audio uses just the native media controls. No video surface or thumbnail decoder.
    @Composable
    private fun AudioControls() {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val artworkSize = (maxHeight - 170.dp).coerceAtMost(212.dp)
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (artworkSize >= 56.dp) {
                    AudioArtwork(Modifier.size(artworkSize))
                    Spacer(Modifier.height(16.dp))
                }
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(144.dp),
                    factory = { PlayerControlView(it).apply {
                        setShowNextButton(false)
                        setShowPreviousButton(false)
                        setShowSubtitleButton(false)
                        setShowTimeoutMs(0)
                    } },
                    update = { controls ->
                        val current = player
                        if (controls.player !== current) {
                            controls.player = current
                            controls.show()
                            current?.prepare()
                        }
                    },
                    onRelease = { it.player = null }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!isFinishing && problem == null) prepareLocal()
    }

    private fun prepareLocal() {
        problem = null
        val factory = ProgressiveMediaSource.Factory { ContentDataSource(applicationContext) }
        val media = factory.createMediaSource(MediaItem.fromUri(source))
        val playback = ExoPlayer.Builder(this).build()
        player = playback
        if (audio) playback.trackSelectionParameters = playback.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        playback.setAudioAttributes(AudioAttributes.DEFAULT, true)
        playback.setHandleAudioBecomingNoisy(true)
        playback.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (player !== playback) return
                problem = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
                        "Файл недоступен. Проверьте папку и разрешение на чтение."
                    else -> "Не удалось воспроизвести файл. Проверьте его или выберите другой плеер."
                }
                releasePlayer()
            }
        })
        playback.setMediaSource(media, position)
        playback.playWhenReady = autoplay
    }

    private fun rememberPosition() {
        val playback = player ?: return
        position = playback.currentPosition.coerceAtLeast(0)
        autoplay = playback.playWhenReady && playback.playbackState != Player.STATE_ENDED
    }

    private fun releasePlayer() {
        val playback = player ?: return
        player = null
        playback.release()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        rememberPosition()
        outState.putLong("position", position)
        outState.putBoolean("autoplay", autoplay)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        rememberPosition()
        releasePlayer()
        super.onStop()
    }
}
