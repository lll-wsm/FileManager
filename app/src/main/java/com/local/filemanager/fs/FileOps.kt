package com.local.filemanager.fs

import java.io.File
import java.io.IOException

/** 本地文件操作。所有方法失败时抛 IOException，由界面层负责提示。 */
object FileOps {

    fun copy(src: File, destDir: File): File {
        ensureNotIntoItself(src, destDir)
        val target = uniqueTarget(destDir, src.name)
        copyInto(src, target)
        return target
    }

    fun move(src: File, destDir: File): File {
        ensureNotIntoItself(src, destDir)
        if (src.parentFile?.absolutePath == destDir.absolutePath) {
            throw IOException("已经在目标文件夹里")
        }
        val target = uniqueTarget(destDir, src.name)
        if (src.renameTo(target)) return target
        // 跨挂载点改名会失败，退回复制后删除
        copyInto(src, target)
        if (!src.deleteRecursively()) throw IOException("源文件删除失败")
        return target
    }

    fun delete(file: File) {
        if (!file.deleteRecursively()) throw IOException("删除失败")
    }

    fun rename(file: File, newName: String): File {
        validateName(newName)
        val target = File(file.parentFile, newName)
        if (target.absolutePath == file.absolutePath) return file
        if (target.exists()) throw IOException("同名项目已存在")
        if (!file.renameTo(target)) throw IOException("重命名失败")
        return target
    }

    fun createFolder(parent: File, name: String): File {
        validateName(name)
        val dir = File(parent, name)
        if (dir.exists()) throw IOException("同名项目已存在")
        if (!dir.mkdirs()) throw IOException("无法创建文件夹")
        return dir
    }

    fun validateName(name: String) {
        if (name.isBlank() || name == "." || name == ".." ||
            name.contains('/') || name.indexOf('\u0000') >= 0
        ) {
            throw IOException("名称不合法")
        }
    }

    private fun ensureNotIntoItself(src: File, destDir: File) {
        if (!src.isDirectory) return
        val srcPath = src.canonicalPath
        val destPath = destDir.canonicalPath
        if (destPath == srcPath || destPath.startsWith("$srcPath${File.separator}")) {
            throw IOException("不能粘贴到自身或子文件夹")
        }
    }

    /** 在 dir 下取一个不冲突的名字：同名时追加 ` (1)`、` (2)`… */
    fun uniqueTarget(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($index)$ext")
            index++
        }
        return candidate
    }

    private fun copyInto(src: File, target: File) {
        if (src.isDirectory) {
            if (!target.mkdirs() && !target.isDirectory) {
                throw IOException("无法创建 ${target.name}")
            }
            val children = src.listFiles() ?: throw IOException("无法读取 ${src.name}")
            children.forEach { child -> copyInto(child, File(target, child.name)) }
        } else {
            src.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output, DEFAULT_BUFFER) }
            }
            target.setLastModified(src.lastModified())
        }
    }

    private const val DEFAULT_BUFFER = 64 * 1024
}
