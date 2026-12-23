package com.local.filemanager.fs

import android.util.Log
import java.io.File

class LocalFsProvider(
    override val label: String = "本机"
) : FsProvider {

    override val id: String = "local"

    override fun list(path: String): List<FsEntry>? {
        val raw = listRaw(path) ?: return null
        return raw.sortedWith(
            compareByDescending<FsEntry> { it.isDirectory }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        )
    }

    /** 仅列举并读取元信息，不做预排序，由调用方按当前排序模式排一次。 */
    fun listRaw(path: String): List<FsEntry>? {
        val dir = File(path)
        if (!dir.isDirectory) {
            Log.w(TAG, "not a directory: $path")
            return null
        }

        val children = dir.listFiles()
        if (children == null) {
            Log.w(TAG, "listFiles() = null at $path (canRead=${dir.canRead()}, exists=${dir.exists()})")
            return null
        }
        Log.d(TAG, "listed ${children.size} entries in $path")

        return children
            .filter { it.name.isNotEmpty() }
            .map { file -> toEntry(file) }
    }

    /**
     * 分批列举目录：先用 dir.list() 零 stat 拿到文件名并按名称排序，
     * 再分批读取 stat（首屏首批立即可交互，后续批次后台补全）。
     */
    fun listBatched(
        path: String,
        firstBatchSize: Int = DEFAULT_FIRST_BATCH,
        batchSize: Int = DEFAULT_BATCH_SIZE,
        maxEntries: Int = Int.MAX_VALUE,
        cancelled: () -> Boolean = { false },
        onBatch: (batch: List<FsEntry>, isLast: Boolean) -> Unit
    ): Boolean {
        val dir = File(path)
        if (!dir.isDirectory) {
            Log.w(TAG, "not a directory: $path")
            return false
        }

        val t0 = System.currentTimeMillis()
        val rawNames = dir.list()
        if (rawNames == null) {
            Log.w(TAG, "list() = null at $path (canRead=${dir.canRead()}, exists=${dir.exists()})")
            return false
        }

        val names = rawNames.filter { it.isNotEmpty() }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .let { if (it.size > maxEntries) it.take(maxEntries) else it }
        val listMs = System.currentTimeMillis() - t0
        Log.d(TAG, "listed ${names.size} names in $path (${listMs}ms)")

        if (names.isEmpty()) {
            onBatch(emptyList(), true)
            return true
        }

        // 小目录一次读完，避免分批刷新开销
        if (names.size <= SMALL_DIR_THRESHOLD) {
            val entries = ArrayList<FsEntry>(names.size)
            for (name in names) {
                if (cancelled()) return false
                entries.add(toEntry(File(dir, name)))
            }
            onBatch(entries, true)
            return true
        }

        var index = 0
        var currentSize = firstBatchSize
        while (index < names.size) {
            if (cancelled()) return false
            val end = minOf(index + currentSize, names.size)
            val batch = ArrayList<FsEntry>(end - index)
            for (i in index until end) {
                if (cancelled()) return false
                batch.add(toEntry(File(dir, names[i])))
            }
            val isLast = end >= names.size
            onBatch(batch, isLast)
            index = end
            currentSize = batchSize
        }
        return true
    }

    private fun toEntry(file: File): FsEntry = FsEntry(
        name = file.name,
        path = file.absolutePath,
        isDirectory = file.isDirectory,
        size = if (file.isFile) file.length() else 0L,
        lastModified = file.lastModified()
    )

    override fun parentOf(path: String): String? {
        val parent = File(path).parentFile ?: return null
        // 到达存储根目录后不再往上，避免跑到 / 上
        return if (parent.absolutePath.length < path.length) parent.absolutePath else null
    }

    private companion object {
        const val TAG = "LocalFs"
        const val SMALL_DIR_THRESHOLD = 80
        const val DEFAULT_FIRST_BATCH = 30
        const val DEFAULT_BATCH_SIZE = 50
    }
}
