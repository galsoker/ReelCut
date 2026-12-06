package il.reelcut.app.android

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import il.reelcut.app.engine.TimeMapper
import il.reelcut.app.export.ExportEffects
import il.reelcut.app.model.ColorFilters
import il.reelcut.app.model.Segment
import il.reelcut.app.platform.AudioPreview
import il.reelcut.app.platform.PreviewPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

/** Preview on Android: ExoPlayer for the clips (with the same GL color effects as export) + one for the background mix. */
@OptIn(UnstableApi::class)
class ExoPreviewPlayer(context: Context) : PreviewPlayer {
    val exo: ExoPlayer = ExoPlayer.Builder(context).build()
    private val bg: ExoPlayer = ExoPlayer.Builder(context).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var mapper = TimeMapper(emptyList())
    private var video: File? = null
    private var segments: List<Segment> = emptyList()
    private var effectsActive = false
    private var onEnded: () -> Unit = {}
    private var bgVolume = 1f

    private val _pos = MutableStateFlow(0L); override val positionMs: StateFlow<Long> = _pos
    private val _playing = MutableStateFlow(false); override val playing: StateFlow<Boolean> = _playing

    init {
        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _playing.value = isPlaying
                if (isPlaying) { syncBg(true); bg.play() } else bg.pause()
            }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) onEnded() }
        })
        scope.launch {
            while (isActive) {
                if (exo.isPlaying) { _pos.value = current(); syncBg(false) }
                delay(16)
            }
        }
    }

    private fun current(): Long {
        val i = exo.currentMediaItemIndex
        val starts = mapper.segmentOutputStarts
        return if (i in starts.indices) starts[i] + exo.currentPosition else exo.currentPosition
    }

    private fun syncBg(force: Boolean) {
        if (bg.mediaItemCount == 0) return
        val pos = current()
        if (force || abs(bg.currentPosition - pos) > 120) bg.seekTo(pos)
        bg.volume = bgVolume
    }

    override fun load(video: File, segments: List<Segment>, startAtMs: Long) {
        this.video = video; this.segments = segments
        mapper = TimeMapper(segments)
        val uri = Uri.fromFile(video)
        val wasPlaying = exo.isPlaying
        exo.setMediaItems(segments.map { s ->
            MediaItem.Builder().setUri(uri).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(s.sourceStartMs).setEndPositionMs(s.sourceEndMs).build()
            ).build()
        })
        exo.prepare()
        seekTo(startAtMs)
        if (wasPlaying) exo.play()
    }

    override fun setBackgroundTrack(file: File?) {
        if (file == null) { bg.clearMediaItems(); return }
        bg.setMediaItem(MediaItem.Builder().setUri(Uri.fromFile(file)).setMediaId(System.nanoTime().toString()).build())
        bg.prepare(); bg.seekTo(_pos.value)
        if (exo.isPlaying) bg.play()
    }

    override fun setOriginalVolume(volume: Float) { exo.volume = volume }
    override fun setBackgroundVolume(volume: Float) { bgVolume = volume; bg.volume = volume }

    override fun setFilters(filters: ColorFilters) {
        val effects = ExportEffects.colorEffects(filters)
        if (effects.isEmpty() && !effectsActive) return
        effectsActive = effects.isNotEmpty()
        exo.setVideoEffects(effects)
        video?.let { load(it, segments, _pos.value) }
    }

    override fun play() = exo.play()
    override fun pause() = exo.pause()

    override fun seekTo(outputMs: Long) {
        val (i, pos) = mapper.locate(outputMs)
        if (exo.mediaItemCount > 0) exo.seekTo(i, pos)
        _pos.value = outputMs.coerceAtLeast(0)
        if (bg.mediaItemCount > 0) bg.seekTo(outputMs)
    }

    override fun setOnEnded(callback: () -> Unit) { onEnded = callback }
    override fun release() { scope.cancel(); exo.release(); bg.release() }
}

class ExoAudioPreview(context: Context) : AudioPreview {
    private val p = ExoPlayer.Builder(context).build()
    private val _playing = MutableStateFlow(false); override val playing: StateFlow<Boolean> = _playing
    init { p.addListener(object : Player.Listener { override fun onIsPlayingChanged(isPlaying: Boolean) { _playing.value = isPlaying } }) }
    override fun play(file: File, startMs: Long) { p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file))); p.prepare(); p.seekTo(startMs); p.play() }
    override fun stop() = p.stop()
    override fun release() = p.release()
}
