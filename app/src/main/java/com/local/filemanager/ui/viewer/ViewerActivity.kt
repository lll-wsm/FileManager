package com.local.filemanager.ui.viewer

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import com.local.filemanager.R
import com.local.filemanager.fs.FileKind
import com.local.filemanager.fs.FileTypes
import com.local.filemanager.ui.ThumbnailLoader
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * 全屏查看器：图片、视频、音频、文本共用。
 * 视频/音频优先用 Media3，不支持的封装或解码失败时自动回退 LibVLC；
 * 统一 OSD 浮层提供播放/暂停、±10 秒防抖快进快退与进度条反馈。
 */
class ViewerActivity : ComponentActivity() {

    private interface PlaybackController {
        fun isPlaying(): Boolean
        fun currentPositionMs(): Long
        fun durationMs(): Long
        fun isSeekable(): Boolean
        fun togglePlay(): Boolean
        fun seekTo(positionMs: Long)
    }

    private var player: ExoPlayer? = null
    private var vlcPlayer: MediaPlayer? = null
    private var vlcAttached = false
    private var controller: PlaybackController? = null

    private var progress: ProgressBar? = null
    private lateinit var osdTop: View
    private lateinit var osdBottom: View
    private lateinit var osdCenterPill: View
    private lateinit var osdCenterIcon: TextView
    private lateinit var osdCenterText: TextView
    private lateinit var osdTime: TextView
    private lateinit var osdDuration: TextView
    private lateinit var osdProgress: ProgressBar

    private val handler = Handler(Looper.getMainLooper())
    private var osdVisible = false
    private var pendingSeekTargetMs: Long? = null
    private var pendingSeekDeltaSec = 0

    private val hideOsdRunnable = Runnable {
        if (controller?.isPlaying() == true) {
            setOsdVisible(false)
        }
    }

    private val hideCenterPillRunnable = Runnable {
        if (controller?.isPlaying() == true && pendingSeekTargetMs == null) {
            hideCenterPill()
        }
    }

    private val commitSeekRunnable = Runnable {
        val target = pendingSeekTargetMs
        val ctrl = controller
        pendingSeekTargetMs = null
        pendingSeekDeltaSec = 0
        if (target != null && ctrl != null) {
            ctrl.seekTo(target)
            updateProgressViews(target, ctrl.durationMs())
        }
        handler.removeCallbacks(hideCenterPillRunnable)
        handler.postDelayed(hideCenterPillRunnable, CENTER_PILL_HIDE_MS)
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            val ctrl = controller ?: return
            if (osdVisible && pendingSeekTargetMs == null) {
                updateProgressViews(ctrl.currentPositionMs(), ctrl.durationMs())
            }
            handler.postDelayed(this, PROGRESS_TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent.getStringExtra(EXTRA_PATH)
        if (path.isNullOrEmpty()) {
            finish()
            return
        }
        val file = File(path)
        if (!file.isFile) {
            toast(R.string.load_failed)
            finish()
            return
        }

        setContentView(R.layout.activity_viewer)
        progress = findViewById(R.id.viewer_progress)
        osdTop = findViewById(R.id.osd_top)
        osdBottom = findViewById(R.id.osd_bottom)
        osdCenterPill = findViewById(R.id.osd_center_pill)
        osdCenterIcon = findViewById(R.id.osd_center_icon)
        osdCenterText = findViewById(R.id.osd_center_text)
        osdTime = findViewById(R.id.osd_time)
        osdDuration = findViewById(R.id.osd_duration)
        osdProgress = findViewById(R.id.osd_progress)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        findViewById<TextView>(R.id.file_name).text = file.name

        when (FileTypes.kindOf(file.name)) {
            FileKind.IMAGE -> showImage(file)
            FileKind.VIDEO -> showVideo(file)
            FileKind.AUDIO -> showAudio(file)
            FileKind.TEXT -> showText(file)
            FileKind.ARCHIVE, FileKind.UNSUPPORTED -> {
                toast(R.string.unsupported_file)
                finish()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        player?.pause()
        vlcPlayer?.let { if (it.isPlaying) it.pause() }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        controller = null
        releaseExoPlayer()
        releaseVlcPlayer()
        super.onDestroy()
    }

    private fun showImage(file: File) {
        val view = findViewById<ImageView>(R.id.image)
        view.visibility = View.VISIBLE
        Thread {
            val bitmap = decodeSampled(file)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (bitmap != null) {
                    view.setImageBitmap(bitmap)
                    progress?.visibility = View.GONE
                } else {
                    toast(R.string.load_failed)
                    finish()
                }
            }
        }.start()
    }

    private fun showText(file: File) {
        val container = findViewById<ScrollView>(R.id.text_container)
        val textView = findViewById<TextView>(R.id.text)
        container.visibility = View.VISIBLE
        Thread {
            val text = readText(file)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                textView.text = text
                progress?.visibility = View.GONE
            }
        }.start()
    }

    private fun showVideo(file: File) {
        // 让出磁盘/U 盘 I/O 给当前播放
        ThumbnailLoader.cancelAllPending()
        val ext = file.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in VLC_FIRST_EXTENSIONS) {
            startVlcPlayback(file, video = true)
            return
        }
        val view = findViewById<PlayerView>(R.id.player_view)
        view.visibility = View.VISIBLE
        view.useController = false
        startExoPlayback(file, video = true) { view.player = it }
    }

    private fun showAudio(file: File) {
        findViewById<View>(R.id.audio_panel).visibility = View.VISIBLE
        findViewById<TextView>(R.id.audio_title).text = file.name
        startExoPlayback(file, video = false)
    }

    @OptIn(UnstableApi::class)
    private fun startExoPlayback(file: File, video: Boolean, attach: (ExoPlayer) -> Unit = {}) {
        // 本地/U 盘播放使用低起播缓冲（250ms），避免默认 2500ms 网络流缓冲拖慢开播与快进
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                LOCAL_MIN_BUFFER_MS,
                LOCAL_MAX_BUFFER_MS,
                LOCAL_PLAYBACK_BUFFER_MS,
                LOCAL_REBUFFER_MS
            )
            .build()
        val exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .build()
        // 跳转到最近关键帧而非逐帧精确解码，电视端快进/快退明显更跟手
        exo.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        player = exo
        exo.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                progress?.visibility = View.GONE
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    progress?.visibility = View.GONE
                    refreshOsdProgress()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                releaseExoPlayer()
                if (video) {
                    findViewById<PlayerView>(R.id.player_view).visibility = View.GONE
                }
                startVlcPlayback(file, video = video)
            }
        })
        attach(exo)
        exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        exo.prepare()
        exo.playWhenReady = true

        attachPlaybackController(object : PlaybackController {
            override fun isPlaying(): Boolean = exo.isPlaying
            override fun currentPositionMs(): Long = exo.currentPosition.coerceAtLeast(0L)
            override fun durationMs(): Long = exo.duration.takeIf { it > 0L } ?: 0L
            override fun isSeekable(): Boolean = exo.isCurrentMediaItemSeekable
            override fun togglePlay(): Boolean {
                val play = !exo.isPlaying
                if (play) exo.play() else exo.pause()
                return play
            }
            override fun seekTo(positionMs: Long) {
                exo.seekTo(positionMs.coerceAtLeast(0L))
            }
        })
    }

    private fun startVlcPlayback(file: File, video: Boolean) {
        if (isFinishing || isDestroyed) return
        progress?.visibility = View.VISIBLE
        val vlcLayout = findViewById<VLCVideoLayout>(R.id.vlc_video_layout)
        vlcLayout.visibility = if (video) View.VISIBLE else View.GONE

        val vlc = obtainLibVlc(applicationContext)
        val mediaPlayer = MediaPlayer(vlc)
        vlcPlayer = mediaPlayer

        if (video) {
            mediaPlayer.attachViews(vlcLayout, null, false, false)
            vlcAttached = true
        }

        mediaPlayer.setEventListener { event ->
            when (event.type) {
                MediaPlayer.Event.Playing,
                MediaPlayer.Event.Vout -> runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progress?.visibility = View.GONE
                    refreshOsdProgress()
                }
                MediaPlayer.Event.EncounteredError -> runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progress?.visibility = View.GONE
                    toast(R.string.load_failed)
                    finish()
                }
            }
        }

        val media = Media(vlc, file.absolutePath)
        try {
            media.setHWDecoderEnabled(true, false)
            mediaPlayer.media = media
        } finally {
            media.release()
        }
        mediaPlayer.play()

        attachPlaybackController(object : PlaybackController {
            override fun isPlaying(): Boolean = mediaPlayer.isPlaying
            override fun currentPositionMs(): Long = mediaPlayer.time.coerceAtLeast(0L)
            override fun durationMs(): Long = mediaPlayer.length.takeIf { it > 0L } ?: 0L
            override fun isSeekable(): Boolean = mediaPlayer.isSeekable && mediaPlayer.length > 0L
            override fun togglePlay(): Boolean {
                val play = !mediaPlayer.isPlaying
                if (play) mediaPlayer.play() else mediaPlayer.pause()
                return play
            }
            override fun seekTo(positionMs: Long) {
                if (mediaPlayer.isSeekable && mediaPlayer.length > 0L) {
                    mediaPlayer.time = positionMs.coerceIn(0L, mediaPlayer.length)
                }
            }
        })
    }

    private fun attachPlaybackController(ctrl: PlaybackController) {
        controller = ctrl
        pendingSeekTargetMs = null
        pendingSeekDeltaSec = 0

        setOsdVisible(true, autoHide = true)
        handler.removeCallbacks(progressTicker)
        handler.post(progressTicker)

        val root = findViewById<View>(R.id.viewer_root)
        root.requestFocus()
        root.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    val nowPlaying = ctrl.togglePlay()
                    if (nowPlaying) {
                        showCenterPill("▶", getString(R.string.player_playing))
                        setOsdVisible(true, autoHide = true)
                        handler.removeCallbacks(hideCenterPillRunnable)
                        handler.postDelayed(hideCenterPillRunnable, CENTER_PILL_HIDE_MS)
                    } else {
                        showCenterPill("⏸", getString(R.string.player_paused))
                        setOsdVisible(true, autoHide = false)
                        handler.removeCallbacks(hideCenterPillRunnable)
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    nudgeSeek(ctrl, +SEEK_STEP_MS)
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    nudgeSeek(ctrl, -SEEK_STEP_MS)
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> {
                    if (osdVisible) {
                        setOsdVisible(false)
                    } else {
                        setOsdVisible(true, autoHide = ctrl.isPlaying())
                    }
                    true
                }
                else -> false
            }
        }
    }

    /** 连续快进/快退先即时更新进度条与中央提示，停止连按 180ms 后再提交真实 Seek。 */
    private fun nudgeSeek(ctrl: PlaybackController, deltaMs: Long) {
        if (!ctrl.isSeekable()) return
        val duration = ctrl.durationMs()
        val base = pendingSeekTargetMs ?: ctrl.currentPositionMs()
        val maxPos = if (duration > 0L) duration else Long.MAX_VALUE
        val target = (base + deltaMs).coerceIn(0L, maxPos)
        val actualDeltaSec = ((target - base) / 1000L).toInt()
        if (actualDeltaSec == 0 && pendingSeekTargetMs == null) return

        pendingSeekTargetMs = target
        pendingSeekDeltaSec += actualDeltaSec

        val icon = if (pendingSeekDeltaSec >= 0) "⏩" else "⏪"
        val label = if (pendingSeekDeltaSec >= 0) {
            getString(R.string.player_seek_forward, pendingSeekDeltaSec)
        } else {
            getString(R.string.player_seek_backward, -pendingSeekDeltaSec)
        }
        val detail = if (duration > 0L) "$label · ${formatTime(target)}" else label
        showCenterPill(icon, detail)

        updateProgressViews(target, duration)
        setOsdVisible(true, autoHide = ctrl.isPlaying())

        handler.removeCallbacks(commitSeekRunnable)
        handler.postDelayed(commitSeekRunnable, SEEK_DEBOUNCE_MS)
    }

    private fun setOsdVisible(visible: Boolean, autoHide: Boolean = true) {
        handler.removeCallbacks(hideOsdRunnable)
        osdVisible = visible
        if (visible) {
            refreshOsdProgress()
            fadeTo(osdTop, true)
            fadeTo(osdBottom, true)
            if (autoHide) {
                handler.postDelayed(hideOsdRunnable, OSD_AUTO_HIDE_MS)
            }
        } else {
            fadeTo(osdTop, false)
            fadeTo(osdBottom, false)
        }
    }

    private fun fadeTo(view: View, show: Boolean) {
        view.animate().cancel()
        if (show) {
            if (view.visibility != View.VISIBLE) {
                view.alpha = 0f
                view.visibility = View.VISIBLE
            }
            view.animate().alpha(1f).setDuration(200).start()
        } else if (view.visibility == View.VISIBLE) {
            view.animate().alpha(0f).setDuration(220).withEndAction {
                view.visibility = View.GONE
            }.start()
        }
    }

    private fun showCenterPill(icon: String, text: String) {
        osdCenterIcon.text = icon
        osdCenterText.text = text
        osdCenterPill.animate().cancel()
        if (osdCenterPill.visibility != View.VISIBLE) {
            osdCenterPill.alpha = 0f
            osdCenterPill.visibility = View.VISIBLE
        }
        osdCenterPill.animate().alpha(1f).setDuration(120).start()
    }

    private fun hideCenterPill() {
        if (osdCenterPill.visibility != View.VISIBLE) return
        osdCenterPill.animate().cancel()
        osdCenterPill.animate().alpha(0f).setDuration(200).withEndAction {
            osdCenterPill.visibility = View.GONE
        }.start()
    }

    private fun refreshOsdProgress() {
        val ctrl = controller ?: return
        if (pendingSeekTargetMs != null) return
        updateProgressViews(ctrl.currentPositionMs(), ctrl.durationMs())
    }

    private fun updateProgressViews(positionMs: Long, durationMs: Long) {
        osdTime.text = formatTime(positionMs)
        osdDuration.text = if (durationMs > 0L) formatTime(durationMs) else "--:--"
        osdProgress.progress = if (durationMs > 0L) {
            ((positionMs * 1000L) / durationMs).toInt().coerceIn(0, 1000)
        } else {
            0
        }
    }

    private fun formatTime(millis: Long): String {
        val totalSec = (millis / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    private fun releaseExoPlayer() {
        if (player != null) {
            findViewById<PlayerView>(R.id.player_view)?.player = null
            player?.release()
            player = null
        }
    }

    private fun releaseVlcPlayer() {
        val mp = vlcPlayer ?: return
        vlcPlayer = null
        mp.setEventListener(null)
        if (vlcAttached) {
            runCatching { mp.detachViews() }
            vlcAttached = false
        }
        // LibVLC stop/release 会等待底层解复用与解码线程退出，必须在后台执行避免阻塞主线程 ANR；
        // 全局 LibVLC 实例保持复用，不再重复销毁/重建。
        Thread({
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }, "vlc-release").start()
    }

    private fun decodeSampled(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_WIDTH &&
            bounds.outHeight / (sample * 2) >= MAX_HEIGHT
        ) {
            sample *= 2
        }

        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, options)
    }

    private fun readText(file: File): String {
        val limit = minOf(file.length(), MAX_TEXT_BYTES.toLong()).toInt()
        val buffer = ByteArray(limit)
        val read = file.inputStream().use { stream ->
            var offset = 0
            while (offset < limit) {
                val count = stream.read(buffer, offset, limit - offset)
                if (count < 0) break
                offset += count
            }
            offset
        }
        val bytes = buffer.copyOf(read)

        // 先按 UTF-8 严格解码，失败再退回 GBK（中文文本常见编码）
        val strictUtf8 = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = runCatching { strictUtf8.decode(ByteBuffer.wrap(bytes)).toString() }
            .getOrElse { String(bytes, Charset.forName("GBK")) }

        val truncated = file.length() > MAX_TEXT_BYTES
        return if (truncated) {
            text + "\n\n" + getString(R.string.text_truncated, MAX_TEXT_BYTES / 1024)
        } else {
            text
        }
    }

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val EXTRA_PATH = "path"
        private const val MAX_WIDTH = 1920
        private const val MAX_HEIGHT = 1080
        private const val MAX_TEXT_BYTES = 512 * 1024
        private const val SEEK_STEP_MS = 10_000L
        private const val SEEK_DEBOUNCE_MS = 180L
        private const val PROGRESS_TICK_MS = 500L
        private const val OSD_AUTO_HIDE_MS = 3_500L
        private const val CENTER_PILL_HIDE_MS = 1_100L
        private const val LOCAL_MIN_BUFFER_MS = 5_000
        private const val LOCAL_MAX_BUFFER_MS = 15_000
        private const val LOCAL_PLAYBACK_BUFFER_MS = 250
        private const val LOCAL_REBUFFER_MS = 500
        private val VLC_FIRST_EXTENSIONS = setOf("rmvb", "wmv", "mpg", "mpeg", "avi")

        @Volatile
        private var sharedLibVlc: LibVLC? = null

        @Synchronized
        private fun obtainLibVlc(appContext: Context): LibVLC {
            sharedLibVlc?.let { return it }
            val options = arrayListOf(
                "--file-caching=150",
                "--avcodec-fast",
                "--drop-late-frames",
                "--skip-frames",
                "--aout=opensles"
            )
            return LibVLC(appContext, options).also { sharedLibVlc = it }
        }

        fun intent(context: Context, path: String): Intent =
            Intent(context, ViewerActivity::class.java).putExtra(EXTRA_PATH, path)
    }
}
