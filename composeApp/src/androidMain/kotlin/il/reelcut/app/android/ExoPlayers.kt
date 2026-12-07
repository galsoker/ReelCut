package il.reelcut.app.android

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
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
class ExoPreviewPlayer(private val context: Context) : PreviewPlayer {
    // Larger look-ahead so the next clip of a jump-cut edit is already decoded when the cut arrives.
    val exo: ExoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 500, 1_000)
                .setBackBuffer(10_000, true)
                .build()
        ).build()
    private val bg: ExoPlayer = ExoPlayer.Builder(context).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var mapper = TimeMapper(emptyList())
    private var video: File? = null
    private var segments: List<Segment> = emptyList()
    private var effectsActive = false
    private var onEnded: () -> Unit = {}
    private var bgVolume = 1f
    private var proxyJob: Transformer? = null
    private var proxySource: File? = null
    /** Baked preview: the whole edit (cuts applied) as ONE continuous low-res file → zero stalls at cuts. */
    private var baked: File? = null
    private var bakeJob: Transformer? = null
    private var bakeKey: String? = null
    private val main = Handler(Looper.getMainLooper())
    private val bakeRunnable = Runnable { startBake() }

    private val _pos = MutableStateFlow(0L); override val positionMs: StateFlow<Long> = _pos
    private val _playing = MutableStateFlow(false); override val playing: StateFlow<Boolean> = _playing

    init {
        instances.add(this)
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
        if (baked != null) return exo.currentPosition
        val i = exo.currentMediaItemIndex
        val starts = mapper.segmentOutputStarts
        return if (i in starts.indices) starts[i] + exo.currentPosition else exo.currentPosition
    }

    private fun syncBg(force: Boolean) {
        if (bg.mediaItemCount == 0) return
        val pos = current()
        if (force || abs(bg.currentPosition - pos) > 250) bg.seekTo(pos)
        bg.volume = bgVolume
    }

    override fun load(video: File, segments: List<Segment>, startAtMs: Long) {
        this.video = video; this.segments = segments
        mapper = TimeMapper(segments)
        val wasPlaying = exo.isPlaying
        val ready = bakedFile(video, segments).takeIf { it.exists() && it.length() > 0 }
        baked = ready
        if (ready != null) {
            main.removeCallbacks(bakeRunnable)
            exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(ready)))
        } else {
            // No separate proxy job: one background encode at a time (many phones have a single HW encoder).
            val src = proxyFile(video).takeIf { it.exists() && it.length() > 0 } ?: video
            val uri = Uri.fromFile(src)
            exo.setMediaItems(segments.map { s ->
                MediaItem.Builder().setUri(uri).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(s.sourceStartMs).setEndPositionMs(s.sourceEndMs).build()
                ).build()
            })
            scheduleBake()
        }
        exo.prepare()
        seekTo(startAtMs)
        if (wasPlaying) exo.play()
    }

    private fun bakedFile(video: File, segments: List<Segment>): File {
        val sig = buildString {
            append(video.absolutePath).append(':').append(video.length()).append(':').append(video.lastModified())
            segments.forEach { append('|').append(it.sourceStartMs).append('-').append(it.sourceEndMs) }
        }
        val key = sig.hashCode().toUInt().toString(16) + "_" + sig.length
        return File(File(context.cacheDir, "proxy").apply { mkdirs() }, "bake_$key.mp4")
    }

    /** Debounced: edits in quick succession (trim drags) only bake once the user stops. */
    private fun scheduleBake() {
        main.removeCallbacks(bakeRunnable)
        bakeJob?.cancel(); bakeJob = null; bakeKey = null
        if (segments.isNotEmpty()) main.postDelayed(bakeRunnable, 700)
    }

    private fun startBake() {
        val video = video ?: return
        val segs = segments.filter { it.durationMs > 40 }
        if (segs.isEmpty()) return
        val out = bakedFile(video, segments)
        if (out.exists()) return
        val key = out.name
        if (bakeKey == key) return
        val (w, h) = proxySize(video) ?: return
        val tmp = File(out.parentFile, out.name + ".tmp")
        runCatching {
            // Proxy (dense keyframes, small) decodes much faster than the 1080p original, if it is ready.
            val src = proxyFile(video).takeIf { it.exists() && it.length() > 0 } ?: video
            val items = segs.map { s ->
                EditedMediaItem.Builder(
                    MediaItem.Builder().setUri(Uri.fromFile(src)).setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(s.sourceStartMs).setEndPositionMs(s.sourceEndMs).build()
                    ).build()
                ).setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT)))).build()
            }
            val t = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(
                            VideoEncoderSettings.Builder().setBitrate(3_000_000).setiFrameIntervalSeconds(0.5f).build()
                        )
                        .setEnableFallback(true)
                        .build()
                )
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        bakeJob = null; bakeKey = null
                        if (!tmp.renameTo(out)) return
                        pruneCache(out)
                        if (this@ExoPreviewPlayer.video == video && bakedFile(video, segments) == out) {
                            load(video, segments, current())
                        }
                    }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        bakeJob = null; bakeKey = null; tmp.delete()
                    }
                })
                .build()
            bakeJob = t; bakeKey = key
            t.start(Composition.Builder(EditedMediaItemSequence(items)).build(), tmp.absolutePath)
        }
    }

    /** Keep the cache small: only the newest few baked previews survive. */
    private fun pruneCache(keep: File) {
        keep.parentFile?.listFiles { f -> f.name.startsWith("bake_") && f.name.endsWith(".mp4") }
            ?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach { if (it != keep) it.delete() }
    }

    /**
     * Phone videos have a keyframe only every ~1 s at full resolution, so every cut makes the decoder
     * run from the previous keyframe → a visible freeze at each transition. Like VN/CapCut we play a
     * low-res proxy with dense keyframes (same timeline), made once in the background and cached.
     */
    private fun proxyFile(video: File): File {
        val key = (video.absolutePath + ":" + video.length() + ":" + video.lastModified()).hashCode().toUInt().toString(16)
        return File(File(context.cacheDir, "proxy").apply { mkdirs() }, "p2_$key.mp4")
    }

    private fun ensureProxy(video: File) {
        if (proxySource == video) return
        proxyJob?.cancel(); proxyJob = null
        proxySource = video
        val out = proxyFile(video)
        val tmp = File(out.parentFile, out.name + ".tmp")
        val (w, h) = proxySize(video) ?: return
        Handler(Looper.getMainLooper()).post {
            if (proxySource != video) return@post
            runCatching {
                val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(video)))
                    .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT))))
                    .build()
                val t = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setEncoderFactory(
                        DefaultEncoderFactory.Builder(context)
                            .setRequestedVideoEncoderSettings(
                                VideoEncoderSettings.Builder().setBitrate(3_000_000).setiFrameIntervalSeconds(0.2f).build()
                            )
                            .setEnableFallback(true)
                            .build()
                    )
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            proxyJob = null
                            if (tmp.renameTo(out) && this@ExoPreviewPlayer.video == video && baked == null) load(video, segments, current())
                        }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            proxyJob = null; tmp.delete()
                        }
                    })
                    .build()
                proxyJob = t
                t.start(item, tmp.absolutePath)
            }
        }
    }

    /** Display size scaled so the long side is 960 px (even numbers); null if the file has no video. */
    private fun proxySize(video: File): Pair<Int, Int>? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(video.absolutePath)
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: return null
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: return null
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            if (rot % 180 != 0) { val t = w; w = h; h = t }
            val k = minOf(1f, 960f / maxOf(w, h))
            (((w * k).toInt() / 2) * 2).coerceAtLeast(2) to (((h * k).toInt() / 2) * 2).coerceAtLeast(2)
        } finally { r.release() }
    }.getOrNull()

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
        if (baked != null) {
            exo.seekTo(outputMs.coerceIn(0, (mapper.outputDurationMs - 1).coerceAtLeast(0)))
        } else {
            val (i, pos) = mapper.locate(outputMs)
            if (exo.mediaItemCount > 0) exo.seekTo(i, pos)
        }
        _pos.value = outputMs.coerceAtLeast(0)
        if (bg.mediaItemCount > 0) bg.seekTo(outputMs)
    }

    override fun setOnEnded(callback: () -> Unit) { onEnded = callback }
    /** Called before an export so the background preview encode never competes for the HW encoder. */
    fun pauseBackgroundWork() {
        main.removeCallbacks(bakeRunnable)
        bakeJob?.cancel(); bakeJob = null; bakeKey = null
    }

    companion object {
        private val instances = java.util.Collections.newSetFromMap(java.util.WeakHashMap<ExoPreviewPlayer, Boolean>())
        fun pauseAllBackgroundWork() = Handler(Looper.getMainLooper()).post { instances.toList().forEach { it.pauseBackgroundWork() } }
    }

    override fun release() {
        instances.remove(this)
        scope.cancel(); exo.release(); bg.release()
        proxySource = null
        main.removeCallbacks(bakeRunnable)
        bakeJob?.let { t -> main.post { t.cancel() } }; bakeJob = null
        proxyJob?.let { t -> Handler(Looper.getMainLooper()).post { t.cancel() } }; proxyJob = null
    }
}

class ExoAudioPreview(context: Context) : AudioPreview {
    private val p = ExoPlayer.Builder(context).build()
    private val _playing = MutableStateFlow(false); override val playing: StateFlow<Boolean> = _playing
    init { p.addListener(object : Player.Listener { override fun onIsPlayingChanged(isPlaying: Boolean) { _playing.value = isPlaying } }) }
    override fun play(file: File, startMs: Long) { p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file))); p.prepare(); p.seekTo(startMs); p.play() }
    override fun stop() = p.stop()
    override fun release() = p.release()
}
