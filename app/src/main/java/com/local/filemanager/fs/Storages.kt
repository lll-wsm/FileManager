package com.local.filemanager.fs

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import com.local.filemanager.R
import java.io.File

/** 一个可浏览的存储起点，比如内部存储或插入的 U 盘。 */
data class StorageRoot(
    val label: String,
    val path: String
)

object Storages {

    fun list(context: Context): List<StorageRoot> {
        val found = LinkedHashMap<String, StorageRoot>()

        Environment.getExternalStorageDirectory()?.absolutePath?.let { internal ->
            found[internal] = StorageRoot(context.getString(R.string.storage_internal), internal)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val manager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            manager?.storageVolumes?.forEach { volume ->
                val dir = volume.directory?.absolutePath ?: return@forEach
                if (found.containsKey(dir)) return@forEach
                val label = volume.getDescription(context)
                    ?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.storage_external)
                found[dir] = StorageRoot(label, dir)
            }
        }

        // 老固件上 StorageManager 可能拿不到外置盘，退回扫 /storage
        File("/storage").listFiles()?.forEach { candidate ->
            if (!candidate.isDirectory) return@forEach
            // self 和 emulated 是内部存储的别名，会重复出一个入口
            if (candidate.name == "self" || candidate.name == "emulated") return@forEach
            val dir = candidate.absolutePath
            if (found.containsKey(dir)) return@forEach
            found[dir] = StorageRoot(candidate.name, dir)
        }

        return found.values.toList()
    }
}
