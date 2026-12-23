package com.local.filemanager.ui

import android.content.Context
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
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * 网格缩略图加载器：
 * - 一级内存 LruCache + 二级磁盘缓存（cacheDir/thumbs，按路径/大小/修改时间校验）
 * - 图片与视频分池异步解码，避免 U 盘视频抽帧阻塞图片加载
 * - 列表复用/滑出屏幕时自动取消排队任务并丢弃过期回调
 */
object ThumbnailLoader {

    private const val DEFAULT_TARGET_PX = 240
    private const val BANNER_TARGET_PX = 480
    private const val DISK_CACHE_DIR = "thumbs"
    private const val DISK_CACHE_MAX_BYTES = 80L * 1024 * 1024
    private const val NEGATIVE_CACHE_MAX = 512

    private val imageExecutor = Executors.newFixedThreadPool(2)
    private val videoExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val pendingTasks = WeakHashMap<ImageView, Future<*>>()
    private val failedKeys = LruCache<String, Boolean>(NEGATIVE_CACHE_MAX)

    private val cache: LruCache<String, Bitmap> =
        object : LruCache<String, Bitmap>(
            (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
        ) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
        }

    fun load(view: ImageView, path: String, kind: FileKind) {
        load(view, path, kind, DEFAULT_TARGET_PX)
    }

    fun loadBanner(view: ImageView, path: String, kind: FileKind) {
        load(view, path, kind, BANNER_TARGET_PX)
    }

    private fun load(view: ImageView, path: String, kind: FileKind, targetPx: Int) {
        cancelPending(view)
        view.animate().cancel()
        view.alpha = 1f
        view.tag = path

        val memKey = "$path|$targetPx"
        val cached = cache.get(memKey)
        if (cached != null) {
            view.scaleType = ImageView.ScaleType.CENTER_CROP
            view.setImageBitmap(cached)
            return
        }

        view.scaleType = ImageView.ScaleType.FIT_CENTER
        view.setImageResource(placeholder(kind))
        if (failedKeys.get(memKey) == true) return

        val appContext = view.context.applicationContext
        val executor = if (kind == FileKind.VIDEO) videoExecutor else imageExecutor
        val future = executor.submit {
            val file = File(path)
            val diskKey = "$path|${file.length()}|${file.lastModified()}|$targetPx"
            val diskFile = diskCacheFile(appContext, diskKey)
            val fromDisk = readFromDisk(diskFile)
            val bitmap = fromDisk ?: runCatching { decode(file, kind, targetPx) }.getOrNull()
                ?.also { decoded -> writeToDisk(appContext, diskFile, decoded) }

            handler.post {
                pendingTasks.remove(view)
                if (bitmap != null) {
                    cache.put(memKey, bitmap)
                    if (view.tag == path) {
                        view.scaleType = ImageView.ScaleType.CENTER_CROP
                        view.alpha = 0f
                        view.setImageBitmap(bitmap)
                        view.animate().alpha(1f).setDuration(120).start()
                    }
                } else {
                    failedKeys.put(memKey, true)
                }
            }
        }
        pendingTasks[view] = future
    }

    /** 列表项被复用或回收时调用，取消排队任务并避免异步结果贴错。 */
    fun clear(view: ImageView) {
        cancelPending(view)
        view.animate().cancel()
        view.alpha = 1f
        view.tag = null
        view.scaleType = ImageView.ScaleType.FIT_CENTER
    }

    /** 进入全屏视频播放时调用，取消尚未开始的后台缩略图任务，把磁盘/U 盘带宽让给播放。 */
    fun cancelAllPending() {
        val snapshot = pendingTasks.values.toList()
        pendingTasks.clear()
        snapshot.forEach { it.cancel(false) }
    }

    private fun cancelPending(view: ImageView) {
        pendingTasks.remove(view)?.cancel(false)
    }

    private fun placeholder(kind: FileKind): Int =
        if (kind == FileKind.VIDEO) R.drawable.ic_fm_file_video else R.drawable.ic_fm_file_image

    private fun decode(file: File, kind: FileKind, targetPx: Int): Bitmap? {
        if (!file.isFile) return null
        return if (kind == FileKind.VIDEO) decodeVideoFrame(file, targetPx) else decodeImage(file, targetPx)
    }

    private fun decodeImage(file: File, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx &&
            bounds.outHeight / (sample * 2) >= targetPx
        ) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }

    private fun decodeVideoFrame(file: File, targetPx: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    1_000_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    targetPx,
                    targetPx
                )
            } else {
                retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?.let { frame ->
                        val scale = targetPx.toFloat() / maxOf(frame.width, frame.height)
                        val width = (frame.width * scale).toInt().coerceAtLeast(1)
                        val height = (frame.height * scale).toInt().coerceAtLeast(1)
                        Bitmap.createScaledBitmap(frame, width, height, true)
                            .also { if (it !== frame) frame.recycle() }
                    }
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun diskCacheFile(context: Context, key: String): File {
        val dir = File(context.cacheDir, DISK_CACHE_DIR)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, sha256(key) + ".jpg")
    }

    private fun readFromDisk(file: File): Bitmap? {
        if (!file.isFile) return null
        return runCatching {
            file.setLastModified(System.currentTimeMillis())
            BitmapFactory.decodeFile(file.absolutePath)
        }.getOrNull()
    }

    private fun writeToDisk(context: Context, file: File, bitmap: Bitmap) {
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            if (!tmp.renameTo(file)) tmp.delete()
            trimDiskCache(File(context.cacheDir, DISK_CACHE_DIR))
        }
    }

    private fun trimDiskCache(dir: File) {
        val files = dir.listFiles() ?: return
        var total = 0L
        for (f in files) total += f.length()
        if (total <= DISK_CACHE_MAX_BYTES) return

        files.sortBy { it.lastModified() }
        for (f in files) {
            if (total <= DISK_CACHE_MAX_BYTES * 3 / 4) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
            sb.append(Character.forDigit(b.toInt() and 0xF, 16))
        }
        return sb.toString()
    }
}
