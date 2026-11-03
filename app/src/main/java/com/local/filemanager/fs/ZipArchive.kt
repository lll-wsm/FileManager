package com.local.filemanager.fs

import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.ZipFile

/** 压缩包内的一条记录。path 是包内完整路径，如 `docs/a.txt`。 */
data class ZipEntryItem(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long
)

object ZipArchive {

    /** 列出压缩包里 `dirPath` 这一层的内容。dirPath 为空表示根。 */
    fun listLevel(archive: File, dirPath: String): List<ZipEntryItem> {
        val prefix = when {
            dirPath.isEmpty() -> ""
            dirPath.endsWith("/") -> dirPath
            else -> "$dirPath/"
        }

        return withArchive(archive) { zip ->
            val seenDirs = HashSet<String>()
            val items = ArrayList<ZipEntryItem>()

            for (entry in zip.entries()) {
                val name = entry.name
                if (!name.startsWith(prefix)) continue
                val rest = name.substring(prefix.length)
                if (rest.isEmpty()) continue

                val slash = rest.indexOf('/')
                if (slash < 0) {
                    items.add(ZipEntryItem(rest, name, false, entry.size))
                } else {
                    val dirName = rest.substring(0, slash)
                    val dirFull = prefix + dirName + "/"
                    if (seenDirs.add(dirFull)) {
                        items.add(ZipEntryItem(dirName, dirFull, true, 0L))
                    }
                }
            }

            items.sortedWith(
                compareByDescending<ZipEntryItem> { it.isDirectory }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            )
        }
    }

    /** 解压全部内容到 destDir，返回写出的文件数。 */
    fun extractAll(archive: File, destDir: File): Int {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw IOException("无法创建 ${destDir.name}")
        }
        val safeRoot = destDir.canonicalPath + File.separator
        var written = 0

        withArchive(archive) { zip ->
            for (entry in zip.entries()) {
                val outFile = File(destDir, entry.name)

                // zip slip 防护：包内路径不能跳出目标目录
                if (!outFile.canonicalPath.startsWith(safeRoot)) {
                    throw IOException("压缩包内路径非法：${entry.name}")
                }

                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        outFile.outputStream().use { output ->
                            input.copyTo(output, BUFFER_SIZE)
                        }
                    }
                    written++
                }
            }
        }
        return written
    }

    /**
     * 很多中文压缩包（Windows 下的 7-Zip、老版 WinRAR）把文件名按 GBK 存，
     * 且不写 UTF-8 标志位。先按 UTF-8 打开，发现解出的名字有替换字符就退回 GBK。
     */
    private fun <T> withArchive(archive: File, block: (ZipFile) -> T): T {
        val utf8 = runCatching { ZipFile(archive, Charsets.UTF_8) }.getOrNull()
        if (utf8 != null) {
            val broken = runCatching {
                utf8.entries().asSequence().any { it.name.indexOf('\uFFFD') >= 0 }
            }.getOrDefault(true)
            if (!broken) return utf8.use(block)
            utf8.close()
        }
        return ZipFile(archive, Charset.forName("GBK")).use(block)
    }

    private const val BUFFER_SIZE = 64 * 1024
}
