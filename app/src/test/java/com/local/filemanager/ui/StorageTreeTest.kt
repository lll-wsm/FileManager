package com.local.filemanager.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class StorageTreeTest {

    private lateinit var root: File
    private lateinit var dir1: File
    private lateinit var sub: File
    private lateinit var dir2: File
    private lateinit var aTxt: File
    private lateinit var bTxt: File
    private lateinit var cTxt: File

    @Before
    fun setUp() {
        StorageUsage.invalidateTrees()
        root = File.createTempFile("usage-tree", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        dir1 = File(root, "dir1").apply { mkdirs() }
        sub = File(dir1, "sub").apply { mkdirs() }
        dir2 = File(root, "dir2").apply { mkdirs() }
        File(root, "empty").mkdirs()
        aTxt = File(root, "a.txt").apply { writeBytes(ByteArray(100)) }
        bTxt = File(dir1, "b.txt").apply { writeBytes(ByteArray(200)) }
        cTxt = File(sub, "c.txt").apply { writeBytes(ByteArray(300)) }
        File(dir2, "d.txt").writeBytes(ByteArray(400))
    }

    @After
    fun tearDown() {
        StorageUsage.invalidateTrees()
        root.deleteRecursively()
    }

    @Test
    fun `scan builds snapshots for every directory`() {
        val tree = StorageUsage.scanTree(root, "root")
        assertNotNull(tree)

        val rootEntries = tree!!.snapshot(root.absolutePath)!!.entries
        assertEquals(listOf("dir1", "dir2", "a.txt"), rootEntries.map { it.name })
        assertEquals(500L, rootEntries.first { it.name == "dir1" }.size)
        assertEquals(400L, rootEntries.first { it.name == "dir2" }.size)
        assertEquals(100L, rootEntries.first { it.name == "a.txt" }.size)

        val dir1Entries = tree.snapshot(dir1.absolutePath)!!.entries
        assertEquals(listOf("sub", "b.txt"), dir1Entries.map { it.name })
        assertEquals(300L, dir1Entries.first { it.name == "sub" }.size)
        assertEquals(200L, dir1Entries.first { it.name == "b.txt" }.size)

        val subEntries = tree.snapshot(sub.absolutePath)!!.entries
        assertEquals(listOf("c.txt"), subEntries.map { it.name })
        assertEquals(300L, subEntries.single().size)
    }

    @Test
    fun `cached tree is reused`() {
        val tree = StorageUsage.scanTree(root, "root")!!
        assertTrue(StorageUsage.cachedTree(root.absolutePath) === tree)
    }

    @Test
    fun `remove subtracts size from all ancestors`() {
        val tree = StorageUsage.scanTree(root, "root")!!

        assertTrue(tree.remove(sub.absolutePath))

        assertNull(tree.snapshot(sub.absolutePath))
        val dir1Entries = tree.snapshot(dir1.absolutePath)!!.entries
        assertEquals(listOf("b.txt"), dir1Entries.map { it.name })
        assertEquals(200L, dir1Entries.single().size)

        val rootEntries = tree.snapshot(root.absolutePath)!!.entries
        assertEquals(200L, rootEntries.first { it.name == "dir1" }.size)
        assertEquals(400L, tree.root.children!!.first { it.name == "dir2" }.size)
    }

    @Test
    fun `onDeleted updates the cached tree without a rescan`() {
        val tree = StorageUsage.scanTree(root, "root")!!
        assertEquals(1000L, tree.root.size)

        StorageUsage.onDeleted(listOf(cTxt.absolutePath, aTxt.absolutePath))

        assertEquals(600L, tree.root.size)
        assertEquals(200L, tree.snapshot(dir1.absolutePath)!!.entries.single().size)
        assertTrue(tree.snapshot(sub.absolutePath)!!.entries.isEmpty())
        assertEquals(listOf("dir2", "dir1"), tree.snapshot(root.absolutePath)!!.entries.map { it.name })
    }
}
