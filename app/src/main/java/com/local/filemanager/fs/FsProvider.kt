package com.local.filemanager.fs

/**
 * 统一文件系统入口。本地、SMB、FTP、WebDAV 各自实现一份，
 * UI 只依赖这个接口，新增协议不需要动界面。
 */
interface FsProvider {
    val id: String
    val label: String

    /** 列举目录内容；返回 null 表示无权访问或读取失败，返回空列表表示目录为空。 */
    fun list(path: String): List<FsEntry>?

    /** 父目录路径；已经是根时返回 null。 */
    fun parentOf(path: String): String?
}
