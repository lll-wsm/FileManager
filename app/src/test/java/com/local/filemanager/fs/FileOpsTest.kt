package com.local.filemanager.fs

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

class FileOpsTest {

    private lateinit var root: File
    private lateinit var source: File
    private lateinit var target: File

    @Before
    fun setUp() {
        root = File.createTempFile("ops-test", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        source = File(root, "source").apply { mkdirs() }
        target = File(root, "target").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun `copy duplicates file content`() {
        val file = File(source, "note.txt").apply { writeText("hello") }
        val copied = FileOps.copy(file, target)
        assertEquals("note.txt", copied.name)
        assertEquals("hello", copied.readText())
        assertTrue(file.exists())
    }

    @Test
    fun `copy duplicates directory tree`() {
        val dir = File(source, "docs").apply { mkdirs() }
        File(dir, "a.txt").writeText("a")
        File(dir, "nested").mkdirs()
        File(dir, "nested/b.txt").writeText("b")

        val copied = FileOps.copy(dir, target)

        assertEquals("docs", copied.name)
        assertEquals("a", File(copied, "a.txt").readText())
        assertEquals("b", File(copied, "nested/b.txt").readText())
    }

    @Test
    fun `copy keeps the original when name already exists`() {
        File(source, "note.txt").writeText("new")
        File(target, "note.txt").writeText("old")

        val copied = FileOps.copy(File(source, "note.txt"), target)

        assertEquals("note (1).txt", copied.name)
        assertEquals("old", File(target, "note.txt").readText())
        assertEquals("new", copied.readText())
    }

    @Test
    fun `move removes the source`() {
        val file = File(source, "note.txt").apply { writeText("data") }
        val moved = FileOps.move(file, target)
        assertFalse(file.exists())
        assertEquals("data", moved.readText())
    }

    @Test
    fun `move refuses to flatten into the same directory`() {
        val file = File(source, "note.txt").apply { writeText("x") }
        runCatching { FileOps.move(file, source) }.also { result ->
            assertTrue(result.exceptionOrNull() is IOException)
        }
        assertTrue(file.exists())
    }

    @Test
    fun `rename changes the name`() {
        val file = File(source, "old.txt").apply { writeText("x") }
        val renamed = FileOps.rename(file, "new.txt")
        assertEquals("new.txt", renamed.name)
        assertFalse(file.exists())
    }

    @Test
    fun `rename refuses an existing name`() {
        File(source, "old.txt").writeText("x")
        File(source, "taken.txt").writeText("y")
        val result = runCatching { FileOps.rename(File(source, "old.txt"), "taken.txt") }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `createFolder creates a directory`() {
        val created = FileOps.createFolder(target, "新建文件夹")
        assertTrue(created.isDirectory)
        assertEquals("新建文件夹", created.name)
    }

    @Test
    fun `createFolder refuses duplicates`() {
        File(target, "dup").mkdirs()
        val result = runCatching { FileOps.createFolder(target, "dup") }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `invalid names are rejected`() {
        listOf("", "   ", ".", "..", "a/b").forEach { name ->
            val result = runCatching { FileOps.validateName(name) }
            assertTrue("应拒绝: $name", result.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun `copy refuses to paste into its own subtree`() {
        val dir = File(source, "outer").apply { mkdirs() }
        val inner = File(dir, "inner").apply { mkdirs() }
        val result = runCatching { FileOps.copy(dir, inner) }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `delete removes a whole tree`() {
        val dir = File(source, "tree").apply { mkdirs() }
        File(dir, "x.txt").writeText("x")
        FileOps.delete(dir)
        assertFalse(dir.exists())
    }
}
