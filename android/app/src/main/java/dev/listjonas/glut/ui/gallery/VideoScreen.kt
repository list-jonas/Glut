package dev.listjonas.glut.ui.gallery

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.text.format.DateUtils
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.listjonas.glut.R
import dev.listjonas.glut.data.CaptureItem
import dev.listjonas.glut.media.Exporter
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.ScreenFrame
import kotlinx.coroutines.delay
import java.io.File
import java.io.IOException
import java.util.Date

/** MediaPlayer with observable state. Used on the main thread only. */
@Stable
private class Player(context: Context, file: File) {
    var ready by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var duration by mutableIntStateOf(0)
        private set
    var position by mutableIntStateOf(0)
        private set
    var aspect by mutableFloatStateOf(4 / 3f)
        private set
    private var sound = false
    private var released = false
    private var seeking = false
    /** The user has not left the app since; a video that only gets ready later stays silent. */
    var visible = true
    private var next = -1
    private val media = MediaPlayer()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val usage = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(usage).setOnAudioFocusChangeListener { if (it < 0) pause() }.build()

    init {
        media.setAudioAttributes(usage)
        media.setOnPreparedListener {
            duration = it.duration.coerceAtLeast(0)
            sound = runCatching { it.trackInfo.any { t -> t.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO } }.getOrDefault(true)
            ready = true
            if (visible) play()
        }
        media.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) aspect = w / h.toFloat() }
        media.setOnCompletionListener { playing = false; position = duration; audio.abandonAudioFocusRequest(focus) }
        media.setOnSeekCompleteListener { seeking = false; if (next >= 0) { val t = next; next = -1; seek(t) } }
        media.setOnErrorListener { _, _, _ -> failed = true; playing = false; ready = false; true }
        try {
            media.setDataSource(file.path)
            media.prepareAsync()
        } catch (_: IOException) { failed = true
        } catch (_: IllegalStateException) { failed = true }
    }

    fun surface(s: Surface?) {
        if (released) return
        media.setSurface(s)
        // A new surface is empty until something is drawn.
        if (s != null && ready && !playing) seek(position)
    }

    fun play() {
        if (!ready || released) return
        if (sound) audio.requestAudioFocus(focus)
        if (position >= duration - 50) { position = 0; seek(0) }
        media.start()
        playing = true
    }

    fun pause() {
        if (!playing || released) return
        media.pause()
        playing = false
        tick()
        audio.abandonAudioFocusRequest(focus)
    }

    /** Only one seek at a time; while one is running just the newest wish is kept. */
    fun seek(ms: Int) {
        if (!ready || released) return
        position = ms
        if (seeking) { next = ms; return }
        seeking = true
        media.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST)
    }

    fun tick() { if (ready && !released && !seeking) position = media.currentPosition.coerceIn(0, duration) }

    fun release() {
        if (released) return
        released = true
        playing = false
        audio.abandonAudioFocusRequest(focus)
        media.release()
    }
}

@Composable
fun VideoScreen(id: String) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    var item by remember(id) { mutableStateOf<CaptureItem?>(null) }
    var missing by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) { item = graph.captures.find(id)?.takeIf { it.video }; missing = item == null }
    val i = item
    if (i != null) Video(i) else ScreenFrame("", nav::back) { padding ->
        if (missing) Broken(Modifier.padding(padding))
    }
}

@Composable
private fun Broken(modifier: Modifier) {
    val nav = LocalNav.current
    Message(Icons.Rounded.BrokenImage, stringResource(R.string.gallery_video_unreadable), stringResource(R.string.gallery_unreadable_hint), modifier) {
        Button(nav::back) { Text(stringResource(R.string.back)) }
    }
}

@Composable
private fun Video(item: CaptureItem) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val actions = rememberActions()
    var deleting by remember { mutableStateOf(false) }
    val player = remember(item.id) { Player(context.applicationContext, item.file) }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.visible = false; player.pause() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { player.visible = true }
    val name = "Glut-${item.id}.mp4"

    ActionsHost(actions) {
        ScreenFrame(
            Exporter.dateTime(Date(item.timeMs)), nav::back,
            actions = {
                IconButton({ player.pause(); actions.withLibrary { actions.run(R.string.gallery_library_failed) { actions.toLibrary(graph.captures, item.file, name, "video/mp4") } } }) {
                    Icon(Icons.Rounded.PhotoLibrary, stringResource(R.string.gallery_to_library))
                }
                IconButton({ player.pause(); actions.run(R.string.gallery_share_failed) { Exporter.share(context, listOf(item.file to name), "video/mp4") } }) { Icon(Icons.Rounded.Share, stringResource(R.string.share)) }
                IconButton({ player.pause(); deleting = true }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
            },
        ) { padding ->
            if (player.failed) Broken(Modifier.padding(padding)) else Column(Modifier.fillMaxSize().padding(padding), horizontalAlignment = Alignment.CenterHorizontally) {
                val label = stringResource(if (player.playing) R.string.gallery_pause else R.string.gallery_play)
                Box(
                    Modifier.weight(1f).fillMaxWidth().background(Color.Black)
                        .clickable(remember { MutableInteractionSource() }, null, player.ready, label) { if (player.playing) player.pause() else player.play() },
                    contentAlignment = Alignment.Center,
                ) {
                    AndroidView({ c -> TextureView(c).apply { surfaceTextureListener = Listener(player) } }, Modifier.aspectRatio(player.aspect)) { it.keepScreenOn = player.playing }
                    if (!player.ready) Progress()
                }
                Controls(player, label)
            }
        }
    }
    if (deleting) ConfirmDialog(
        stringResource(R.string.gallery_delete_video), stringResource(R.string.gallery_delete_text), stringResource(R.string.delete), { deleting = false }, destructive = true,
    ) { actions.run(R.string.gallery_delete_failed) { player.release(); graph.captures.delete(listOf(item)); nav.back() } }
}

private class Listener(private val player: Player) : TextureView.SurfaceTextureListener {
    private var surface: Surface? = null
    override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { surface = Surface(t).also(player::surface) }
    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = Unit
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { player.surface(null); surface?.release(); surface = null; return true }
}

@Composable
private fun Controls(player: Player, label: String) {
    LaunchedEffect(player.playing) { while (player.playing) { player.tick(); delay(50) } }
    Row(
        Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledIconButton({ if (player.playing) player.pause() else player.play() }, Modifier.size(56.dp), enabled = player.ready) {
            Icon(if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, label, Modifier.size(32.dp))
        }
        SeekBar(player, Modifier.weight(1f))
    }
}

@Composable
private fun SeekBar(player: Player, modifier: Modifier) {
    val title = stringResource(R.string.gallery_position)
    var resume by remember { mutableStateOf(false) }
    val now = DateUtils.formatElapsedTime(player.position / 1000L)
    val all = DateUtils.formatElapsedTime((player.duration + 500) / 1000L)
    Column(modifier) {
        Slider(
            player.position.toFloat(),
            { if (player.playing) { resume = true; player.pause() }; player.seek(it.toInt()) },
            Modifier.semantics { contentDescription = title; stateDescription = "$now / $all" }, player.ready && player.duration > 0,
            valueRange = 0f..player.duration.coerceAtLeast(1).toFloat(), onValueChangeFinished = { if (resume) { resume = false; player.play() } },
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
            Text(now, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(all, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
