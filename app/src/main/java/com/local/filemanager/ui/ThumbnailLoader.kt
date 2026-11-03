package com.local.filemanager.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.local.filemanager.R
import com.local.filemanager.fs.FileKind
import java.io.File
import java.util.concurrent.Executors

/** 网格缩略图：后台解码 + 内存缓存，滚动出屏幕的回调靠 tag 丢弃。 */
object ThumbnailLoader {

    private const val TARGET_PX = 240

    private val executor = Executors.newFixedThreadPool(2)
    private val handler = Handler(Looper.getMainLooper())

    private val cache: LruCache<String, Bitmap> =
        object : LruCache<String, Bitmap>(
            (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
        ) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
        }

    fun load(view: ImageView, path: String, kind: FileKind) {
        view.tag = path
        view.scaleType = ImageView.ScaleType.CENTER_CROP

        val cached = cache.get(path)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }

        view.setImageResource(placeholder(kind))
        executor.execute {
            val bitmap = runCatching { decode(path, kind) }.getOrNull()
            handler.post {
                if (bitmap != null) {
                    cache.put(path, bitmap)
                    if (view.tag == path) view.setImageBitmap(bitmap)
                }
            }
        }
    }

    /** 列表项被复用到别的文件时调用，避免异步结果贴错。 */
    fun clear(view: ImageView) {
        view.tag = null
        view.scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private fun placeholder(kind: FileKind): Int =
        if (kind == FileKind.VIDEO) R.drawable.ic_video else R.drawable.ic_image

    private fun decode(path: String, kind: FileKind): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        return if (kind == FileKind.VIDEO) decodeVideoFrame(file) else decodeImage(file)
    }

    private fun decodeImage(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_PX &&
            bounds.outHeight / (sample * 2) >= TARGET_PX
        ) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }

    private fun decodeVideoFrame(file: File): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    1_000_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    TARGET_PX,
                    TARGET_PX
                )
            } else {
                retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?.let { frame ->
                        Bitmap.createScaledBitmap(frame, TARGET_PX, TARGET_PX, true)
                            .also { if (it !== frame) frame.recycle() }
                    }
            }
        } catch (error: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
