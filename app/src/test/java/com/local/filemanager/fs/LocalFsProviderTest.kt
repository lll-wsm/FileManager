package com.local.filemanager.fs

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class LocalFsProviderTest {

    private lateinit var root: File
    private val provider = LocalFsProvider()

    @Before
    fun setUp() {
        root = File.createTempFile("fs-test", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        File(root, "Zeta").mkdirs()
        File(root, "alpha").mkdirs()
        File(root, "beta.txt").writeText("hello")
        File(root, "Alpha.txt").writeText("x")
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun `directories come before files and names sort case insensitively`() {
        val names = provider.list(root.absolutePath)!!.map { it.name }
        assertEquals(listOf("alpha", "Zeta", "Alpha.txt", "beta.txt"), names)
    }

    @Test
    fun `file entries report size and directories report zero`() {
        val entries = provider.list(root.absolutePath)!!
        val file = entries.first { it.name == "beta.txt" }
        val dir = entries.first { it.name == "alpha" }
        assertEquals(5L, file.size)
        assertTrue(!file.isDirectory)
        assertTrue(dir.isDirectory)
        assertEquals(0L, dir.size)
    }

    @Test
    fun `parentOf walks up one level`() {
        val nested = File(root, "alpha/nested")
        nested.mkdirs()
        assertEquals(
            File(root, "alpha").absolutePath,
            provider.parentOf(nested.absolutePath)
        )
    }

    @Test
    fun `parentOf returns null at filesystem root`() {
        assertNull(provider.parentOf("/"))
    }

    @Test
    fun `missing directory returns null instead of throwing`() {
        assertNull(provider.list("/definitely/not/here"))
    }

    @Test
    fun `entries report lastModified timestamp`() {
        val entries = provider.list(root.absolutePath)!!
        val file = entries.first { it.name == "beta.txt" }
        assertTrue(file.lastModified > 0L)
    }

    @Test
    fun `listBatched emits all entries in batches and supports cancellation`() {
        for (i in 1..95) {
            File(root, "file_%03d.txt".format(i)).writeText("v")
        }
        val batches = ArrayList<List<FsEntry>>()
        var lastCount = 0
        val ok = provider.listBatched(
            path = root.absolutePath,
            firstBatchSize = 20,
            batchSize = 30
        ) { batch, isLast ->
            batches.add(batch)
            if (isLast) lastCount++
        }
        assertTrue(ok)
        assertEquals(1, lastCount)
        assertTrue(batches.size > 1)
        assertEquals(20, batches.first().size)
        assertEquals(99, batches.sumOf { it.size })

        var cancelledBatches = 0
        val aborted = provider.listBatched(
            path = root.absolutePath,
            firstBatchSize = 20,
            batchSize = 30,
            cancelled = { cancelledBatches >= 1 }
        ) { _, _ ->
            cancelledBatches++
        }
        assertTrue(!aborted)
        assertEquals(1, cancelledBatches)
    }
}
