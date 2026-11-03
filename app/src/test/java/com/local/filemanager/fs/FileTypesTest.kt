package com.local.filemanager.fs

import org.junit.Assert.assertEquals
import org.junit.Test

class FileTypesTest {

    @Test
    fun `images are recognized regardless of case`() {
        listOf("a.jpg", "b.JPEG", "c.png", "d.gif", "e.webp", "f.bmp", "g.heic", "h.HEIF")
            .forEach { assertEquals(it, FileKind.IMAGE, FileTypes.kindOf(it)) }
    }

    @Test
    fun `videos are recognized`() {
        listOf("a.mp4", "b.mkv", "c.avi", "d.mov", "e.ts", "f.flv", "g.rmvb", "h.MP4")
            .forEach { assertEquals(it, FileKind.VIDEO, FileTypes.kindOf(it)) }
    }

    @Test
    fun `text files are recognized`() {
        listOf("a.txt", "b.md", "c.log", "d.json", "e.xml", "f.csv", "g.ini")
            .forEach { assertEquals(it, FileKind.TEXT, FileTypes.kindOf(it)) }
    }

    @Test
    fun `unknown and missing extensions are unsupported`() {
        listOf("a.apk", "b.pdf", "c.docx", "noext", "d.", ".hidden").forEach {
            assertEquals(it, FileKind.UNSUPPORTED, FileTypes.kindOf(it))
        }
    }

    @Test
    fun `dotted names keep the last extension`() {
        assertEquals(FileKind.TEXT, FileTypes.kindOf("backup.2026.11.txt"))
        assertEquals(FileKind.UNSUPPORTED, FileTypes.kindOf("archive.tar.gz"))
    }
}
