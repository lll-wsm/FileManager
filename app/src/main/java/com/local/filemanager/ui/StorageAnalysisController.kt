package com.local.filemanager.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.local.filemanager.R
import com.local.filemanager.fs.Storages
import java.io.File
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 存储空间分析：中转页 -> 扫描 -> 结果。
 *
 * 扫描在后台线程进行，可随时取消；结果由 [StorageUsage] 缓存，侧边栏占用条复用。
 * 电视端所有操作都用遥控器完成：开始、取消、逐级下钻和返回都有明确的焦点落点。
 */
class StorageAnalysisController(
    private val activity: Activity,
    parent: ViewGroup,
    private val onClose: () -> Unit
) {
    private enum class Phase { INTRO, SCANNING, RESULT }

    private val rootView: View = LayoutInflater.from(activity)
        .inflate(R.layout.view_storage_analysis, parent, false)

    private val backButton: ImageView = rootView.findViewById(R.id.sa_back)
    private val refreshButton: ImageView = rootView.findViewById(R.id.sa_refresh)
    private val closeButton: ImageView = rootView.findViewById(R.id.sa_close)
    private val titleView: TextView = rootView.findViewById(R.id.sa_title)
    private val subtitleView: TextView = rootView.findViewById(R.id.sa_subtitle)

    private val introView: View = rootView.findViewById(R.id.sa_intro)
    private val scanView: View = rootView.findViewById(R.id.sa_scan)
    private val resultView: View = rootView.findViewById(R.id.sa_result)

    private val startButton: View = rootView.findViewById(R.id.sa_start)
    private val cancelButton: View = rootView.findViewById(R.id.sa_cancel)
    private val scanStatus: TextView = rootView.findViewById(R.id.sa_scan_status)
    private val scanPath: TextView = rootView.findViewById(R.id.sa_scan_path)

    private val introUsed: TextView = rootView.findViewById(R.id.sa_intro_used)
    private val introFree: TextView = rootView.findViewById(R.id.sa_intro_free)
    private val introTotal: TextView = rootView.findViewById(R.id.sa_intro_total)
    private val introBar: StorageBarView = rootView.findViewById(R.id.sa_intro_bar)

    private val resultUsed: TextView = rootView.findViewById(R.id.sa_result_used)
    private val resultFree: TextView = rootView.findViewById(R.id.sa_result_free)
    private val resultTotal: TextView = rootView.findViewById(R.id.sa_result_total)
    private val resultBar: StorageBarView = rootView.findViewById(R.id.sa_result_bar)

    private val statusView: TextView = rootView.findViewById(R.id.sa_status)
    private val treemapLabel: TextView = rootView.findViewById(R.id.sa_treemap_label)
    private val listView: RecyclerView = rootView.findViewById(R.id.sa_list)
    private val treemap: StorageTreemapView = rootView.findViewById(R.id.sa_treemap)
    private val rowAdapter = RowAdapter()

    private val worker = Executors.newSingleThreadExecutor()
    private var usageTree: UsageTree? = null
    private var overviewEntries: List<UsageEntry> = emptyList()
    private var overviewTotal = 0L
    private val colors: IntArray = intArrayOf(
        R.color.fm_seg_1, R.color.fm_seg_2, R.color.fm_seg_3, R.color.fm_seg_4,
        R.color.fm_seg_5, R.color.fm_seg_6, R.color.fm_seg_7, R.color.fm_seg_8
    ).map { ContextCompat.getColor(activity, it) }.toIntArray()

    private var phase = Phase.INTRO
    private var rootPath: String = ""
    private var currentPath: String = ""
    private val pathStack = ArrayDeque<String>()
    private var scanToken = 0
    private var volumeTotal = 0L
    private var volumeFree = 0L

    init {
        backButton.setOnClickListener { if (!handleBack()) onClose() }
        refreshButton.setOnClickListener { refresh() }
        closeButton.setOnClickListener { onClose() }
        startButton.setOnClickListener { beginScan() }
        cancelButton.setOnClickListener { cancelScan() }
        listOf(backButton, refreshButton, closeButton, startButton, cancelButton)
            .forEach { FocusScale.apply(it, 1.06f) }

        listView.layoutManager = LinearLayoutManager(activity)
        listView.adapter = rowAdapter
        listView.itemAnimator = null
        listView.setHasFixedSize(true)
    }

    fun view(): View = rootView

    fun show(rootPath: String) {
        this.rootPath = rootPath
        currentPath = rootPath
        pathStack.clear()
        usageTree = StorageUsage.cachedTree(rootPath)
        showIntro()
    }

    fun hide() {
        scanToken++
        worker.shutdownNow()
        // 树缓存放在 StorageUsage 里，关闭面板后仍可复用。
    }

    /** 返回 true 表示面板内部已处理返回，false 表示应关闭面板。 */
    fun handleBack(): Boolean {
        return when (phase) {
            Phase.SCANNING -> {
                cancelScan()
                true
            }
            Phase.RESULT -> {
                if (pathStack.isNotEmpty()) {
                    currentPath = pathStack.pop()
                    beginScan()
                    true
                } else {
                    // 结果根级返回：直接回主界面，不再经过介绍页
                    false
                }
            }
            Phase.INTRO -> false
        }
    }

    private fun showIntro() {
        phase = Phase.INTRO
        introView.visibility = View.VISIBLE
        scanView.visibility = View.GONE
        resultView.visibility = View.GONE
        refreshButton.visibility = View.GONE

        titleView.text = activity.getString(R.string.storage_analysis_title)
        subtitleView.text = rootLabel()
        backButton.isFocusable = true
        backButton.alpha = 1f

        updateVolume()
        renderIntroSummary()
        startButton.post { startButton.requestFocus() }
    }

    private fun beginScan() {
        // 已经有完整目录树时，进入子目录或返回上级都直接查缓存，不再扫描。
        val tree = usageTree ?: StorageUsage.cachedTree(rootPath)
        if (tree != null) {
            usageTree = tree
            val cached = tree.snapshot(currentPath)
            if (cached != null) {
                render(cached)
                return
            }
        }

        phase = Phase.SCANNING
        introView.visibility = View.GONE
        resultView.visibility = View.GONE
        scanView.visibility = View.VISIBLE
        refreshButton.visibility = View.GONE

        titleView.text = activity.getString(R.string.storage_analysis_title)
        subtitleView.text = rootLabel()
        scanStatus.text = activity.getString(R.string.storage_scanning, 0)
        scanPath.text = currentPath
        cancelButton.post { cancelButton.requestFocus() }

        scan()
    }

    private fun scan() {
        val token = ++scanToken
        worker.execute {
            // 一次把整棵目录树扫完，后续下钻只查树。
            val tree = StorageUsage.scanTree(
                File(rootPath),
                rootLabel(),
                onProgress = { count ->
                    activity.runOnUiThread {
                        if (token == scanToken && phase == Phase.SCANNING) {
                            scanStatus.text = activity.getString(R.string.storage_scanning, count)
                        }
                    }
                },
                cancelled = { token != scanToken },
                onEntry = { name ->
                    activity.runOnUiThread {
                        if (token == scanToken && phase == Phase.SCANNING) {
                            scanPath.text = activity.getString(R.string.storage_scan_folder, name)
                        }
                    }
                }
            )
            activity.runOnUiThread {
                if (token != scanToken) return@runOnUiThread
                if (tree == null) {
                    showIntro()
                    AppToast.show(activity, activity.getString(R.string.storage_empty))
                    return@runOnUiThread
                }
                usageTree = tree
                if (tree.truncated) {
                    AppToast.show(
                        activity,
                        activity.getString(R.string.storage_truncated),
                        long = true
                    )
                }
                val snapshot = tree.snapshot(currentPath)
                if (snapshot == null) {
                    showIntro()
                    AppToast.show(activity, activity.getString(R.string.storage_empty))
                } else {
                    render(snapshot)
                }
            }
        }
    }

    private fun cancelScan() {
        if (phase != Phase.SCANNING) return
        scanToken++
        showIntro()
        AppToast.show(activity, activity.getString(R.string.storage_cancelled))
    }

    private fun refresh() {
        when (phase) {
            Phase.INTRO -> {
                updateVolume()
                renderIntroSummary()
                startButton.requestFocus()
            }
            Phase.RESULT -> {
                StorageUsage.invalidateTrees()
                usageTree = null
                beginScan()
            }
            Phase.SCANNING -> Unit
        }
    }

    private fun render(snapshot: UsageSnapshot?) {
        if (snapshot == null) {
            showIntro()
            AppToast.show(activity, activity.getString(R.string.storage_empty))
            return
        }

        phase = Phase.RESULT
        introView.visibility = View.GONE
        scanView.visibility = View.GONE
        resultView.visibility = View.VISIBLE
        refreshButton.visibility = View.VISIBLE
        backButton.isFocusable = true
        backButton.alpha = 1f

        titleView.text = if (currentPath == rootPath) {
            activity.getString(R.string.storage_analysis_title)
        } else {
            File(currentPath).name.ifEmpty { activity.getString(R.string.storage_analysis_title) }
        }
        subtitleView.text = activity.getString(
            R.string.storage_analysis_available,
            formatSize(snapshot.free),
            formatSize(snapshot.total)
        )

        resultUsed.text = activity.getString(R.string.storage_used, formatSize(snapshot.used))
        resultFree.text = activity.getString(R.string.storage_free_short, formatSize(snapshot.free))
        resultTotal.text = activity.getString(
            R.string.storage_volume_total,
            rootLabel(),
            formatSize(snapshot.total)
        )
        resultBar.setUsage(snapshot.used, snapshot.total)

        val entries = snapshot.entries.filter { it.size > 0L }
        if (entries.isEmpty()) {
            rowAdapter.clear()
            treemap.setData(emptyList(), colors)
            treemapLabel.text = activity.getString(R.string.storage_treemap_all, formatSize(0))
            statusView.visibility = View.VISIBLE
            statusView.text = activity.getString(R.string.storage_empty)
            refreshButton.requestFocus()
            return
        }

        overviewEntries = entries
        overviewTotal = entries.sumOf { it.size }.coerceAtLeast(1L)
        buildRows(entries)
        showOverview()
        listView.postDelayed({
            if (phase == Phase.RESULT) {
                val holder = listView.findViewHolderForAdapterPosition(0)
                if (holder != null) holder.itemView.requestFocus() else listView.requestFocus()
            }
        }, 50)
    }

    private fun updateVolume() {
        val disk = File(rootPath)
        volumeTotal = disk.totalSpace
        volumeFree = disk.usableSpace
    }

    private fun renderIntroSummary() {
        val used = (volumeTotal - volumeFree).coerceAtLeast(0L)
        introUsed.text = activity.getString(R.string.storage_used, formatSize(used))
        introFree.text = activity.getString(R.string.storage_free_short, formatSize(volumeFree))
        introTotal.text = activity.getString(
            R.string.storage_volume_total,
            rootLabel(),
            formatSize(volumeTotal)
        )
        introBar.setUsage(used, volumeTotal)
    }

    private fun buildRows(entries: List<UsageEntry>) {
        rowAdapter.submit(entries)
        listView.scrollToPosition(0)
    }

    private data class RowData(
        val overview: Boolean,
        val entry: UsageEntry?,
        val index: Int,
        val total: Long
    )

    private class RowHolder(
        view: View,
        val iconWrap: FrameLayout,
        val icon: ImageView,
        val name: TextView,
        val size: TextView,
        val percent: TextView,
        val chevron: ImageView
    ) : RecyclerView.ViewHolder(view)

    private inner class RowAdapter : RecyclerView.Adapter<RowHolder>() {
        private val rows = ArrayList<RowData>()

        fun submit(entries: List<UsageEntry>) {
            rows.clear()
            val total = entries.sumOf { it.size }.coerceAtLeast(1L)
            rows.add(RowData(true, null, 0, total))
            entries.forEachIndexed { index, entry ->
                rows.add(RowData(false, entry, index, total))
            }
            notifyDataSetChanged()
        }

        fun clear() {
            rows.clear()
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder = createRowHolder()

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            val data = rows[position]
            if (data.overview) {
                bindOverviewRow(holder, data.total)
            } else {
                bindEntryRow(holder, data.entry!!, data.index, data.total)
            }
        }
    }

    private fun createRowHolder(): RowHolder {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(2)
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            setPadding(dp(10), 0, dp(8), 0)
            setBackgroundResource(R.drawable.bg_fm_dialog_item)
            isFocusable = true
            isClickable = true
        }

        val iconWrap = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(10) }
        }
        val icon = ImageView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
        }
        iconWrap.addView(icon)

        val name = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(activity.getColor(R.color.fm_text))
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val size = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(activity.getColor(R.color.fm_text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }

        val percent = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(activity.getColor(R.color.fm_text_tertiary))
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(dp(46), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            }
        }

        val chevron = ImageView(activity).apply {
            setImageResource(R.drawable.ic_fm_chevron_right)
            setColorFilter(activity.getColor(R.color.fm_text_tertiary))
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginStart = dp(4) }
        }

        row.addView(iconWrap)
        row.addView(name)
        row.addView(size)
        row.addView(percent)
        row.addView(chevron)
        return RowHolder(row, iconWrap, icon, name, size, percent, chevron)
    }

    private fun bindOverviewRow(holder: RowHolder, total: Long) {
        val accent = activity.getColor(R.color.fm_accent)
        holder.iconWrap.background = roundedBackground(accent, 30)
        holder.icon.setImageResource(R.drawable.ic_fm_chart)
        holder.icon.clearColorFilter()
        holder.name.text = activity.getString(R.string.storage_all)
        holder.size.text = formatSize(total)
        holder.percent.text = activity.getString(R.string.storage_percent, 100)
        holder.chevron.visibility = View.GONE
        holder.itemView.setOnClickListener { showOverview() }
        FocusScale.apply(holder.itemView, 1.02f, onFocusChange = { if (it) showOverview() })
    }

    private fun bindEntryRow(holder: RowHolder, entry: UsageEntry, index: Int, total: Long) {
        val color = colors[index % colors.size]
        holder.iconWrap.background = roundedBackground(color, 36)
        holder.icon.setImageResource(if (entry.isDirectory) R.drawable.ic_fm_folder else R.drawable.ic_file)
        holder.icon.setColorFilter(color)
        holder.name.text = entry.name
        holder.size.text = formatSize(entry.size)
        holder.percent.text = activity.getString(
            R.string.storage_percent,
            ((entry.size * 100) / total).toInt()
        )
        holder.chevron.visibility = if (entry.isDirectory) View.VISIBLE else View.GONE
        holder.itemView.setOnClickListener {
            if (entry.isDirectory) {
                pathStack.push(currentPath)
                currentPath = entry.path
                beginScan()
            }
        }
        FocusScale.apply(holder.itemView, 1.02f, onFocusChange = { if (it) previewEntry(entry) })
    }

    private fun roundedBackground(color: Int, alpha: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(8).toFloat()
        setColor(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)))
    }

    private fun showOverview() {
        treemap.setFocused(-1)
        treemapLabel.text = activity.getString(
            R.string.storage_treemap_all,
            formatSize(overviewTotal)
        )
        statusView.visibility = View.GONE
        applyTreemap(overviewEntries)
    }

    private fun previewEntry(entry: UsageEntry) {
        treemap.setFocused(-1)
        if (!entry.isDirectory) {
            showPreview(entry.name, entry.size, listOf(entry))
            return
        }
        val snapshot = usageTree?.snapshot(entry.path)
        if (snapshot == null) {
            showPreview(entry.name, entry.size, emptyList())
        } else {
            showPreview(entry.name, entry.size, snapshot.entries.filter { it.size > 0L })
        }
    }

    private fun showPreview(name: String, size: Long, entries: List<UsageEntry>) {
        treemapLabel.text = activity.getString(R.string.storage_treemap_folder, name, formatSize(size))
        if (entries.isEmpty()) {
            treemap.setData(emptyList(), colors)
            statusView.visibility = View.VISIBLE
            statusView.text = activity.getString(R.string.storage_empty)
            return
        }
        statusView.visibility = View.GONE
        applyTreemap(entries)
    }

    /** 树状图只画最大的几块，长尾合并成「其他」，避免出现大量细条。 */
    private fun applyTreemap(entries: List<UsageEntry>) {
        if (entries.isEmpty()) {
            treemap.setData(emptyList(), colors)
            return
        }
        val analyzedTotal = entries.sumOf { it.size }.coerceAtLeast(1L)
        val top = ArrayList<UsageEntry>()
        var covered = 0L
        for (entry in entries) {
            if (top.size >= 6) break
            if (top.isNotEmpty() && entry.size.toDouble() / analyzedTotal < 0.03) break
            top.add(entry)
            covered += entry.size
        }
        val rest = analyzedTotal - covered
        val display = if (rest > 0L) {
            top + UsageEntry(activity.getString(R.string.storage_other), "", rest, false)
        } else {
            top
        }
        val palette = IntArray(display.size) { index ->
            if (rest > 0L && index == display.lastIndex) {
                activity.getColor(R.color.fm_seg_8)
            } else {
                colors[index % colors.size]
            }
        }
        treemap.setData(display, palette)
    }

    private fun currentFolderLabel(): String =
        if (currentPath == rootPath) rootLabel()
        else File(currentPath).name.ifEmpty { rootLabel() }

    private fun rootLabel(): String =
        Storages.list(activity).firstOrNull { it.path == rootPath }?.label
            ?: File(rootPath).name.ifEmpty { activity.getString(R.string.storage_analysis_title) }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes / 1024.0
        var index = 0
        while (value >= 1024.0 && index < units.lastIndex) {
            value /= 1024.0
            index++
        }
        return String.format(Locale.US, "%.2f %s", value, units[index])
    }

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
