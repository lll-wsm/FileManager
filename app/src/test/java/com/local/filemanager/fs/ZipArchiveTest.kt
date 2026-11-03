package com.local.filemanager.fs

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipArchiveTest {

    private lateinit var dir: File
    private lateinit var archive: File
    private lateinit var dest: File

    @Before
    fun setUp() {
        dir = File.createTempFile("zip-test", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        archive = File(dir, "sample.zip")
        dest = File(dir, "out")

        ZipOutputStream(archive.outputStream()).use { zip ->
            addEntry(zip, "readme.txt", "hello")
            addEntry(zip, "docs/a.txt", "aaa")
            addEntry(zip, "docs/nested/b.txt", "bbb")
        }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun addEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray())
        zip.closeEntry()
    }

    @Test
    fun `root level lists directories first`() {
        val items = ZipArchive.listLevel(archive, "")
        assertEquals(listOf("docs", "readme.txt"), items.map { it.name })
        assertTrue(items[0].isDirectory)
        assertEquals("docs/", items[0].path)
        assertEquals(5L, items[1].size)
    }

    @Test
    fun `nested level lists only its own children`() {
        val items = ZipArchive.listLevel(archive, "docs/")
        assertEquals(listOf("nested", "a.txt"), items.map { it.name })
    }

    @Test
    fun `missing directory returns empty list`() {
        assertTrue(ZipArchive.listLevel(archive, "nope/").isEmpty())
    }

    @Test
    fun `extractAll writes every file`() {
        val written = ZipArchive.extractAll(archive, dest)
        assertEquals(3, written)
        assertEquals("hello", File(dest, "readme.txt").readText())
        assertEquals("aaa", File(dest, "docs/a.txt").readText())
        assertEquals("bbb", File(dest, "docs/nested/b.txt").readText())
    }

    @Test
    fun `extractAll rejects entries escaping the target directory`() {
        val evil = File(dir, "evil.zip")
        ZipOutputStream(evil.outputStream()).use { zip ->
            addEntry(zip, "../escaped.txt", "bad")
        }
        val result = runCatching { ZipArchive.extractAll(evil, File(dir, "safe")) }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `uniqueTarget avoids overwriting existing extraction`() {
        File(dir, "sample").mkdirs()
        val target = FileOps.uniqueTarget(dir, "sample")
        assertEquals("sample (1)", target.name)
    }
}
