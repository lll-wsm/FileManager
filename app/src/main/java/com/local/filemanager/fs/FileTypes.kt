package com.local.filemanager.fs

import java.util.Locale

enum class FileKind { IMAGE, VIDEO, AUDIO, TEXT, ARCHIVE, UNSUPPORTED }

object FileTypes {

    private val IMAGES = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif"
    )

    private val VIDEOS = setOf(
        "mp4", "mkv", "avi", "mov", "ts", "flv", "webm",
        "rmvb", "3gp", "m4v", "mpg", "mpeg", "wmv"
    )

    private val AUDIOS = setOf(
        "mp3", "flac", "wav", "aac", "ogg", "m4a", "wma", "ape", "opus"
    )

    private val TEXTS = setOf(
        "txt", "md", "log", "json", "xml", "csv", "ini",
        "conf", "cfg", "properties", "yaml", "yml"
    )

    private val ARCHIVES = setOf("zip")

    fun kindOf(name: String): FileKind {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return when {
            ext in IMAGES -> FileKind.IMAGE
            ext in VIDEOS -> FileKind.VIDEO
            ext in AUDIOS -> FileKind.AUDIO
            ext in TEXTS -> FileKind.TEXT
            ext in ARCHIVES -> FileKind.ARCHIVE
            else -> FileKind.UNSUPPORTED
        }
    }
}
