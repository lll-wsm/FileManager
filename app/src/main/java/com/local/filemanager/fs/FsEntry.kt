package com.local.filemanager.fs

/**
 * 一次目录列举得到的一条记录。字段只描述展示所需，不持有 File 句柄。
 */
data class FsEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long
)
