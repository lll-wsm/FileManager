package com.local.filemanager.ui.viewer

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.local.filemanager.R
import com.local.filemanager.fs.FileKind
import com.local.filemanager.fs.FileTypes
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * 全屏查看器：图片、视频、音频、文本共用。
 * 播放类用 Media3，方向键左右 ±10 秒，确认键播放/暂停。
 */
class ViewerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private var progress: ProgressBar? = null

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
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun showImage(file: File) {
        val view = findViewById<ImageView>(R.id.image)
        view.visibility = View.VISIBLE
        Thread {
            val bitmap = decodeSampled(file)
            runOnUiThread {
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
                textView.text = text
                progress?.visibility = View.GONE
            }
        }.start()
    }

    private fun showVideo(file: File) {
        val view = findViewById<PlayerView>(R.id.player_view)
        view.visibility = View.VISIBLE
        view.useController = false
        startPlayback(file) { view.player = it }
    }

    private fun showAudio(file: File) {
        findViewById<View>(R.id.audio_panel).visibility = View.VISIBLE
        findViewById<TextView>(R.id.audio_title).text = file.name
        startPlayback(file)
    }

    private fun startPlayback(file: File, attach: (ExoPlayer) -> Unit = {}) {
        val exo = ExoPlayer.Builder(this).build()
        player = exo
        exo.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                progress?.visibility = View.GONE
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    progress?.visibility = View.GONE
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                progress?.visibility = View.GONE
                toast(R.string.load_failed)
                finish()
            }
        })
        attach(exo)
        exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        exo.prepare()
        exo.playWhenReady = true

        val root = findViewById<View>(R.id.viewer_root)
        root.requestFocus()
        root.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (exo.isPlaying) exo.pause() else exo.play()
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    exo.seekTo(exo.currentPosition + SEEK_STEP_MS)
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    exo.seekTo((exo.currentPosition - SEEK_STEP_MS).coerceAtLeast(0L))
                    true
                }
                else -> false
            }
        }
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

        fun intent(context: Context, path: String): Intent =
            Intent(context, ViewerActivity::class.java).putExtra(EXTRA_PATH, path)
    }
}
