package com.local.filemanager.fs

import android.util.Log
import java.io.File

class LocalFsProvider(
    override val label: String = "本机"
) : FsProvider {

    override val id: String = "local"

    override fun list(path: String): List<FsEntry>? {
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
            .map { file ->
                FsEntry(
                    name = file.name,
                    path = file.absolutePath,
                    isDirectory = file.isDirectory,
                    size = if (file.isFile) file.length() else 0L,
                    lastModified = file.lastModified()
                )
            }
            .sortedWith(
                compareByDescending<FsEntry> { it.isDirectory }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            )
    }

    override fun parentOf(path: String): String? {
        val parent = File(path).parentFile ?: return null
        // 到达存储根目录后不再往上，避免跑到 / 上
        return if (parent.absolutePath.length < path.length) parent.absolutePath else null
    }

    private companion object {
        const val TAG = "LocalFs"
    }
}
