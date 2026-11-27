package com.local.filemanager.ui

import android.content.Context
import com.local.filemanager.R
import java.io.File

/** 一个目录/文件在占用分析里的条目。 */
data class UsageEntry(
    val name: String,
    val path: String,
    val size: Long,
    val isDirectory: Boolean
)

/** 一次目录扫描的结果。 */
data class UsageSnapshot(
    val rootPath: String,
    val total: Long,
    val used: Long,
    val free: Long,
    val entries: List<UsageEntry>,
    val scannedAt: Long
)

/** 完整目录树节点；目录的 [children] 保存直接子项，文件为 null。 */
class UsageNode(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    var size: Long,
    val children: MutableList<UsageNode>?,
    var parent: UsageNode?
)

/**
 * 一次扫描得到的完整目录树。
 *
 * 每个目录的直接子项和大小都已经在树里，进入子目录或返回上级只需要查树，
 * 不再读磁盘。删除文件时可以调用 [remove] 把大小从所有上级目录扣掉。
 */
class UsageTree(
    val root: UsageNode,
    val scannedAt: Long,
    /** 内容超出分析预算时为 true，此时只统计了部分数据。 */
    val truncated: Boolean = false
) {
    private val index = HashMap<String, UsageNode>()

    init {
        val stack = ArrayDeque<UsageNode>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            index[node.path] = node
            node.children?.forEach { stack.add(it) }
        }
    }

    val rootPath: String get() = root.path

    @Synchronized
    fun snapshot(path: String): UsageSnapshot? {
        val node = index[path] ?: return null
        val entries = node.children.orEmpty()
            .filter { it.size > 0L }
            .map { UsageEntry(it.name, it.path, it.size, it.isDirectory) }
            .sortedByDescending { it.size }
        val disk = File(root.path)
        val total = disk.totalSpace
        val free = disk.usableSpace
        return UsageSnapshot(
            rootPath = path,
            total = total,
            used = (total - free).coerceAtLeast(0L),
            free = free,
            entries = entries,
            scannedAt = scannedAt
        )
    }

    /** 删除路径后，从缓存里移除节点，并把大小从所有上级目录里扣掉。 */
    @Synchronized
    fun remove(path: String): Boolean {
        val node = index[path] ?: return false
        val parent = node.parent ?: return false
        parent.children?.remove(node)
        var ancestor: UsageNode? = parent
        while (ancestor != null) {
            ancestor.size = (ancestor.size - node.size).coerceAtLeast(0L)
            ancestor = ancestor.parent
        }
        val stack = ArrayDeque<UsageNode>()
        stack.add(node)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            index.remove(current.path)
            current.children?.forEach { stack.add(it) }
        }
        return true
    }
}

/**
 * 存储占用扫描与缓存。
 *
 * 扫描只在后台线程执行；一次扫描会把整棵目录树算完并缓存，
 * 之后下钻、返回、悬停预览都直接查树，不再重复读磁盘。
 */
object StorageUsage {

    private const val TREE_TTL_MS = 15 * 60 * 1000L
    private const val PROGRESS_STEP = 128

    /** 内存与耗时预算：超大 U 盘上全量建树会撑爆低内存电视。 */
    private const val MAX_NODES = 80_000
    private const val MAX_FILES = 200_000

    private val trees = HashMap<String, UsageTree>()

    fun cachedTree(rootPath: String): UsageTree? = synchronized(trees) {
        val tree = trees[rootPath] ?: return null
        if (System.currentTimeMillis() - tree.scannedAt > TREE_TTL_MS) {
            trees.remove(rootPath)
            return null
        }
        tree
    }

    fun putTree(tree: UsageTree) = synchronized(trees) {
        trees[tree.rootPath] = tree
    }

    fun invalidateTrees() = synchronized(trees) {
        trees.clear()
    }

    /** 删除成功后调用：直接从缓存树里扣掉对应大小，不需要重新扫描。 */
    fun onDeleted(paths: Collection<String>) {
        if (paths.isEmpty()) return
        synchronized(trees) {
            trees.values.forEach { tree -> paths.forEach { tree.remove(it) } }
        }
    }

    /**
     * 一次性把 [root] 下的目录树扫完：每个目录的直接子项和大小都会进缓存。
     * [onProgress] 按已扫描文件数回调；[onEntry] 回调根目录下的文件夹名。
     */
    fun scanTree(
        root: File,
        rootName: String,
        onProgress: (Int) -> Unit = {},
        cancelled: () -> Boolean = { false },
        onEntry: (String) -> Unit = {}
    ): UsageTree? {
        if (!root.isDirectory) return null
        val rootNode = UsageNode(rootName, root.absolutePath, true, 0L, ArrayList(), null)
        val allNodes = ArrayList<UsageNode>()
        allNodes.add(rootNode)
        val dirs = ArrayDeque<Pair<File, UsageNode>>()
        dirs.add(root to rootNode)
        var scanned = 0
        var truncated = false

        while (dirs.isNotEmpty() && !truncated) {
            if (cancelled()) return null
            val (dir, parent) = dirs.removeLast()
            val children = dir.listFiles() ?: continue
            for (file in children) {
                if (cancelled()) return null
                if (allNodes.size >= MAX_NODES || scanned >= MAX_FILES) {
                    truncated = true
                    break
                }
                if (file.isDirectory) {
                    val node = UsageNode(file.name, file.absolutePath, true, 0L, ArrayList(), parent)
                    parent.children!!.add(node)
                    allNodes.add(node)
                    if (parent === rootNode) onEntry(file.name)
                    dirs.add(file to node)
                } else {
                    scanned++
                    if (scanned % PROGRESS_STEP == 0) onProgress(scanned)
                    val node = UsageNode(file.name, file.absolutePath, false, file.length(), null, parent)
                    parent.children!!.add(node)
                    allNodes.add(node)
                }
            }
        }

        // 子节点先于父节点创建，逆序累加即可得到每个目录的总大小。
        for (i in allNodes.indices.reversed()) {
            val node = allNodes[i]
            val parent = node.parent ?: continue
            parent.size += node.size
        }

        val tree = UsageTree(rootNode, System.currentTimeMillis(), truncated)
        putTree(tree)
        return tree
    }
}

/** 分布条与树状图共用的配色和分段。 */
object StoragePalette {

    fun colors(context: Context): IntArray = intArrayOf(
        R.color.fm_seg_1, R.color.fm_seg_2, R.color.fm_seg_3, R.color.fm_seg_4,
        R.color.fm_seg_5, R.color.fm_seg_6, R.color.fm_seg_7, R.color.fm_seg_8
    ).map { context.getColor(it) }.toIntArray()

    /** 占用条分段：已分析内容里最大的几项 + 「其他」。 */
    fun segments(context: Context, snapshot: UsageSnapshot, maxSegments: Int = 5): List<StorageBarView.Segment> {
        val palette = colors(context)
        val positive = snapshot.entries.filter { it.size > 0L }
        val top = positive.take(maxSegments)
        val result = ArrayList<StorageBarView.Segment>(top.size + 1)
        top.forEachIndexed { index, entry ->
            result.add(StorageBarView.Segment(entry.size, palette[index % palette.size]))
        }
        val other = positive.sumOf { it.size } - top.sumOf { it.size }
        if (other > 0L) {
            result.add(StorageBarView.Segment(other, context.getColor(R.color.fm_seg_8)))
        }
        return result
    }
}
