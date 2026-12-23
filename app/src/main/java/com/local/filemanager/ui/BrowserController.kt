package com.local.filemanager.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.util.TypedValue
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.local.filemanager.R
import com.local.filemanager.fs.FileKind
import com.local.filemanager.fs.FileOps
import com.local.filemanager.fs.FileTypes
import com.local.filemanager.fs.FsEntry
import com.local.filemanager.fs.LocalFsProvider
import com.local.filemanager.fs.Storages
import com.local.filemanager.fs.StorageRoot
import com.local.filemanager.fs.ZipArchive
import com.local.filemanager.ui.archive.ArchiveActivity
import com.local.filemanager.ui.viewer.ViewerActivity
import java.io.File
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executors

private enum class SortMode { NAME_ASC, NAME_DESC, SIZE_DESC, DATE_DESC }

class BrowserController(
    private val activity: Activity,
    parent: ViewGroup,
    private val onShare: () -> Unit = {},
    private val onStorageAnalysis: (String) -> Unit = {}
) {

    private val context: Context = activity
    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val provider = LocalFsProvider()
    private var roots = Storages.list(context)
    private var rootPaths = roots.map { it.path }.toSet()
    private var mediaReceiverRegistered = false
    private val mediaReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            refreshStorageRoots()
        }
    }
    private val adapter = FileAdapter(::onItemClick, ::onItemLongClick)
    private val worker = Executors.newSingleThreadExecutor()
    /** 目录列举专用线程：慢速外部存储（NTFS U 盘）上 listFiles 可能阻塞数秒。 */
    private val loadWorker = Executors.newCachedThreadPool()
    private var loadToken = 0
    private var loading = false

    private val rootView: View =
        LayoutInflater.from(context).inflate(R.layout.view_browser, parent, false)

    private val sidebarList: LinearLayout = rootView.findViewById(R.id.sidebar_items)
    private val storageBar: StorageBarView = rootView.findViewById(R.id.storage_bar)
    private val storageUsage: TextView = rootView.findViewById(R.id.storage_usage)
    private val storageFooter: View = rootView.findViewById(R.id.storage_footer)
    private val titleView: TextView = rootView.findViewById(R.id.folder_title)
    private val normalActions: View = rootView.findViewById(R.id.normal_actions)
    private val selectionActions: View = rootView.findViewById(R.id.selection_actions)
    private val selectionCount: TextView = rootView.findViewById(R.id.selection_count)
    private val backAction: ImageView = rootView.findViewById(R.id.action_back)
    private val forwardAction: ImageView = rootView.findViewById(R.id.action_forward)
    private val gridAction: ImageView = rootView.findViewById(R.id.action_grid)
    private val listAction: ImageView = rootView.findViewById(R.id.action_list)
    private val sortAction: ImageView = rootView.findViewById(R.id.action_sort)
    private val newFolderAction: ImageView = rootView.findViewById(R.id.action_new_folder)
    private val pasteAction: ImageView = rootView.findViewById(R.id.action_paste)
    private val selectAction: ImageView = rootView.findViewById(R.id.action_select)
    private val shareAction: ImageView = rootView.findViewById(R.id.action_share)
    private val moreAction: ImageView = rootView.findViewById(R.id.action_more)
    private val selCopy: TextView = rootView.findViewById(R.id.action_sel_copy)
    private val selCut: TextView = rootView.findViewById(R.id.action_sel_cut)
    private val selDelete: TextView = rootView.findViewById(R.id.action_sel_delete)
    private val selCancel: TextView = rootView.findViewById(R.id.action_sel_cancel)
    private val listHeader: View = rootView.findViewById(R.id.list_header)
    private val emptyBox: View = rootView.findViewById(R.id.empty)
    private val emptyText: TextView = rootView.findViewById(R.id.empty_text)
    private val loadingRing: View = rootView.findViewById(R.id.loading_ring)
    private val grid: RecyclerView = rootView.findViewById(R.id.file_grid)
    private val pathbar: LinearLayout = rootView.findViewById(R.id.pathbar)

    private val quickLinkViews = HashMap<String, View>()
    private val storageViews = HashMap<String, View>()

    private var currentPath: String = roots.firstOrNull()?.path ?: "/"
    private var showHidden: Boolean = prefs.getBoolean(KEY_SHOW_HIDDEN, false)
    private var useExternalPlayer: Boolean = prefs.getBoolean(KEY_EXTERNAL_PLAYER, false)
    private var spanCount: Int = prefs.getInt(KEY_COLUMNS, DEFAULT_COLUMNS)
    private var viewMode: ViewMode = runCatching {
        ViewMode.valueOf(prefs.getString(KEY_VIEW_MODE, ViewMode.GRID.name) ?: ViewMode.GRID.name)
    }.getOrDefault(ViewMode.GRID)
    private var sortMode: SortMode = runCatching {
        SortMode.valueOf(prefs.getString(KEY_SORT, SortMode.NAME_ASC.name) ?: SortMode.NAME_ASC.name)
    }.getOrDefault(SortMode.NAME_ASC)

    private val backStack = ArrayDeque<String>()
    private val forwardStack = ArrayDeque<String>()

    private var clipboardPaths: List<String> = emptyList()
    private var clipboardCut: Boolean = false

    private var selectionMode: Boolean = false
    private val selectedPaths = LinkedHashSet<String>()
    private var currentItems: List<FileItem> = emptyList()

    /** 目录缓存：原始条目与已构建的界面项都保留，命中时零构建直接绘制。 */
    private data class Listing(
        val entries: List<FsEntry>,
        val items: List<FileItem>,
        val sort: SortMode,
        val hidden: Boolean,
        val at: Long
    )

    /** 每个目录离开时的滚动位置与焦点项，返回时恢复。 */
    private data class UiState(val scrollIndex: Int, val focusedPath: String?)

    private val listings = HashMap<String, Listing>()
    private val uiStates = HashMap<String, UiState>()
    private val revalidating = HashSet<String>()
    private var pendingRefresh = false
    private var loadingPlaceholder: Runnable? = null
    /** 首屏列表拿到焦点之前，忽略「用户已离开列表」的判断。 */
    private var initialFocusDone = false

    fun view(): View = rootView

    /** 共享等覆盖层关闭后，把焦点还给文件列表。 */
    fun requestFocus() {
        val focused = grid.findFocus()
        val target = if (focused != null && focused !== grid) {
            focused
        } else {
            (0 until grid.childCount).map { grid.getChildAt(it) }.firstOrNull()
        }
        if (target != null) target.requestFocus() else grid.requestFocus()
    }

    /** 窗口刚拿到焦点时补一次：冷启动首帧可能还没布局出格子。 */
    fun ensureFocus() {
        val focused = rootView.findFocus()
        if (initialFocusDone && focused != null && focused !== grid) {
            // 焦点是在窗口还没拿到焦点时设置的，补一次状态刷新
            focused.refreshDrawableState()
            return
        }
        val index = (grid.layoutManager as? LinearLayoutManager)
            ?.findFirstVisibleItemPosition()
            ?.coerceAtLeast(0) ?: 0
        focusWhenReady(index, FOCUS_RETRY_COUNT)
    }

    fun attach() {
        grid.adapter = adapter
        grid.itemAnimator = null
        grid.setHasFixedSize(true)
        // 上下翻页时少做一次重新绑定，焦点移动更稳
        grid.setItemViewCacheSize(24)
        applyLayoutManager()

        titleView.isFocusable = false
        titleView.isClickable = false
        storageUsage.isFocusable = false
        selectionCount.isFocusable = false
        listHeader.isFocusable = false
        (listHeader as ViewGroup).descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

        backAction.setOnClickListener { goBack() }
        forwardAction.setOnClickListener { goForward() }
        gridAction.setOnClickListener { setViewMode(ViewMode.GRID) }
        listAction.setOnClickListener { setViewMode(ViewMode.LIST) }
        sortAction.setOnClickListener { cycleSort() }
        newFolderAction.setOnClickListener { showNewFolderDialog() }
        pasteAction.setOnClickListener { paste() }
        selectAction.setOnClickListener { enterSelectionMode() }
        shareAction.setOnClickListener { onShare() }
        moreAction.setOnClickListener { showMoreOptions() }
        storageFooter.setOnClickListener {
            onStorageAnalysis(rootFor(currentPath)?.path ?: currentPath)
        }

        selCopy.setOnClickListener { applySelectionToClipboard(cut = false) }
        selCut.setOnClickListener { applySelectionToClipboard(cut = true) }
        selDelete.setOnClickListener { confirmDeleteSelected() }
        selCancel.setOnClickListener { exitSelectionMode() }

        listOf(
            backAction, forwardAction, gridAction, listAction, sortAction,
            newFolderAction, pasteAction, selectAction, shareAction, moreAction,
            selCopy, selCut, selDelete, selCancel
        ).forEach { FocusScale.apply(it, 1.06f) }

        buildSidebar()
        registerMediaReceiver()
        updateActions()
        navigateTo(currentPath)
    }

    private fun applyLayoutManager() {
        adapter.viewMode = viewMode
        adapter.columns = spanCount
        grid.layoutManager = if (viewMode == ViewMode.LIST) {
            LinearLayoutManager(context)
        } else {
            GridLayoutManager(context, spanCount)
        }
        listHeader.visibility = if (viewMode == ViewMode.LIST) View.VISIBLE else View.GONE
    }

    fun release() {
        loadToken++
        if (mediaReceiverRegistered) {
            runCatching { context.unregisterReceiver(mediaReceiver) }
            mediaReceiverRegistered = false
        }
        worker.shutdownNow()
        loadWorker.shutdownNow()
    }

    private fun registerMediaReceiver() {
        if (mediaReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(context, mediaReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        mediaReceiverRegistered = true
    }

    private fun refreshStorageRoots() {
        val latest = Storages.list(context)
        if (latest == roots) return
        val removedPaths = rootPaths - latest.map { it.path }.toSet()
        roots = latest
        rootPaths = latest.map { it.path }.toSet()
        if (removedPaths.isNotEmpty()) {
            listings.keys.removeAll { path -> removedPaths.any { path == it || path.startsWith("$it/") } }
        }
        buildSidebar()
        updateSidebarSelection()
        if (rootFor(currentPath) == null) {
            val fallback = roots.firstOrNull()?.path ?: "/"
            backStack.clear()
            forwardStack.clear()
            navigateTo(fallback, recordHistory = false)
        }
    }

    /** 分析面板关闭后刷新侧边栏占用条。 */
    fun refreshUsage() {
        updateStorageUsage()
    }

    /** 从解压等会修改文件的页面返回时调用；查看器返回不会走这里，列表保持原样。 */
    fun onResumed() {
        refreshStorageRoots()
        if (pendingRefresh) {
            pendingRefresh = false
            refresh()
        }
    }

    /** 重新读取当前目录（文件操作或解压后），保留滚动与焦点。 */
    fun refresh() {
        if (selectionMode || loading) return
        saveUiState(currentPath)
        listings.remove(currentPath)
        navigateTo(currentPath, recordHistory = false)
    }

    /** 返回 false 表示已经在存储根目录，调用方应退出。 */
    fun goUp(): Boolean {
        if (selectionMode) {
            exitSelectionMode()
            return true
        }
        val up = upPath() ?: return false
        navigateTo(up)
        return true
    }

    // ---- 侧边栏 ----

    private fun buildSidebar() {
        sidebarList.removeAllViews()
        quickLinkViews.clear()
        storageViews.clear()

        val primary = roots.firstOrNull()

        addSidebarSection(R.string.sidebar_favorites)
        if (primary != null) {
            listOf(
                Triple(R.string.shortcut_download, "Download", R.drawable.ic_fm_download),
                Triple(R.string.shortcut_documents, "Documents", R.drawable.ic_fm_doc),
                Triple(R.string.shortcut_pictures, "Pictures", R.drawable.ic_fm_image),
                Triple(R.string.shortcut_movies, "Movies", R.drawable.ic_fm_video),
                Triple(R.string.shortcut_music, "Music", R.drawable.ic_fm_audio),
                Triple(R.string.shortcut_desktop, "Desktop", R.drawable.ic_fm_desktop)
            ).forEach { (labelRes, dirName, iconRes) ->
                val dir = File(primary.path, dirName)
                if (!dir.isDirectory) return@forEach
                val item = addSidebarItem(context.getString(labelRes), iconRes) {
                    navigateTo(dir.absolutePath)
                }
                quickLinkViews[dir.absolutePath] = item
            }
        }

        addSidebarSection(R.string.sidebar_locations)
        roots.forEach { root ->
            storageViews[root.path] = addSidebarItem(root.label, R.drawable.ic_fm_drive) {
                navigateTo(root.path)
            }
        }

        addSidebarSection(R.string.sidebar_share)
        addSidebarItem(context.getString(R.string.share_entry), R.drawable.ic_fm_share) {
            onShare()
        }

        // 遥控器：从最后一个侧边栏条目向下可落到存储占用入口
        val lastSidebarItem = sidebarList.getChildAt(sidebarList.childCount - 1)
        if (lastSidebarItem != null) {
            lastSidebarItem.id = View.generateViewId()
            lastSidebarItem.nextFocusDownId = R.id.storage_footer
            storageFooter.nextFocusUpId = lastSidebarItem.id
        }
    }

    private fun addSidebarSection(titleRes: Int) {
        val title = LayoutInflater.from(context)
            .inflate(R.layout.item_sidebar_section, sidebarList, false) as TextView
        title.text = context.getString(titleRes)
        title.isFocusable = false
        sidebarList.addView(title)
    }

    private fun addSidebarItem(label: String, iconRes: Int, onClick: () -> Unit): View {
        val item = LayoutInflater.from(context)
            .inflate(R.layout.item_sidebar, sidebarList, false)
        (item as ViewGroup).descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        item.findViewById<ImageView>(R.id.sidebar_icon).setImageResource(iconRes)
        item.findViewById<TextView>(R.id.sidebar_label).text = label
        item.setOnClickListener { onClick() }
        sidebarList.addView(item)
        return item
    }

    private fun updateSidebarSelection() {
        quickLinkViews.values.forEach {
            it.isSelected = false
            it.refreshDrawableState()
        }
        storageViews.values.forEach {
            it.isSelected = false
            it.refreshDrawableState()
        }

        val exactQuick = quickLinkViews[currentPath]
        if (exactQuick != null) {
            exactQuick.isSelected = true
            exactQuick.refreshDrawableState()
            return
        }
        val root = rootFor(currentPath) ?: return
        storageViews[root.path]?.let {
            it.isSelected = true
            it.refreshDrawableState()
        }
    }

    private fun updateStorageUsage() {
        val root = rootFor(currentPath) ?: roots.firstOrNull()
        if (root == null) {
            storageUsage.text = ""
            storageBar.setUsage(0L, 0L)
            return
        }
        val targetPath = root.path
        val targetLabel = root.label
        loadWorker.execute {
            val disk = File(targetPath)
            val total = disk.totalSpace
            val used = if (total > 0L) (total - disk.usableSpace).coerceAtLeast(0L) else 0L
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val activeRoot = rootFor(currentPath) ?: roots.firstOrNull()
                if (activeRoot?.path != targetPath) return@runOnUiThread
                if (total <= 0L) {
                    storageUsage.text = targetLabel
                    storageBar.setUsage(0L, 0L)
                } else {
                    storageUsage.text = context.getString(
                        R.string.storage_usage,
                        formatSize(used),
                        formatSize(total)
                    )
                    // 侧边栏只表达真实的「已用 / 总量」，分类配色留给分析面板。
                    storageBar.setUsage(used, total)
                }
            }
        }
    }

    // ---- 导航 ----

    private fun rootFor(path: String): StorageRoot? =
        roots.firstOrNull { path == it.path || path.startsWith("${it.path}/") }

    private fun upPath(): String? =
        if (rootPaths.contains(currentPath)) null else provider.parentOf(currentPath)

    private fun displayName(path: String): String {
        val root = rootFor(path)
        if (root != null && path == root.path) return root.label
        if (root != null) return path.removePrefix(root.path).trim('/').substringAfterLast('/')
        return path.substringAfterLast('/').ifEmpty { path }
    }

    private fun navigateTo(path: String, focusPosition: Int = 0, recordHistory: Boolean = true) {
        if (path != currentPath) {
            saveUiState(currentPath)
            if (selectionMode) {
                selectionMode = false
                selectedPaths.clear()
            }
        }
        if (recordHistory && path != currentPath) {
            backStack.push(currentPath)
            forwardStack.clear()
        }
        currentPath = path

        val root = rootFor(path)
        titleView.text = if (root != null && path == root.path) root.label else displayName(path)

        updateSidebarSelection()
        updateStorageUsage()
        updateActions()
        buildPathbar()
        updateHistoryButtons()

        // 目录列举放到后台线程，主线程只负责界面状态，避免 U 盘等慢速存储触发 ANR
        val token = ++loadToken
        val cached = listings[path]
        if (cached != null) {
            // 命中缓存：零构建直接绘制，再在后台校验有没有变化
            val items = if (cached.sort == sortMode && cached.hidden == showHidden) {
                cached.items
            } else {
                // 排序或显示隐藏变了：本地重排，不用等重新读磁盘
                val entries = sortEntries(cached.entries)
                buildItems(entries, upPath() != null, showHidden)
                    .also { putListing(path, entries, it) }
            }
            applyListing(path, items, focusPosition, preserveCurrent = false)
            revalidate(path, token)
        } else {
            loadListing(path, token, focusPosition)
        }
    }

    private fun loadListing(path: String, token: Int, focusPosition: Int) {
        loading = true
        // 有旧内容时先留在屏幕上，稍后仍未读完再显示「正在加载」，常规目录不会闪一下空白；
        // 首屏本来就没有内容可留，立即给出加载提示。
        val hasContent = adapter.itemCount > 0
        val showPlaceholder = Runnable {
            if (token != loadToken || path != currentPath || !loading) return@Runnable
            currentItems = emptyList()
            adapter.submit(emptyList())
            showStatus(R.string.loading_dir, spinning = true)
            grid.requestFocus()
        }
        cancelLoadingPlaceholder()
        loadingPlaceholder = showPlaceholder
        if (hasContent) {
            grid.postDelayed(showPlaceholder, LOADING_PLACEHOLDER_DELAY_MS)
        } else {
            showPlaceholder.run()
        }

        val includeParent = upPath() != null
        val mode = sortMode
        val hidden = showHidden
        loadWorker.execute {
            val accumulated = ArrayList<FsEntry>()
            var batchIndex = 0
            val ok = provider.listBatched(
                path = path,
                maxEntries = MAX_ENTRIES,
                cancelled = { token != loadToken || path != currentPath }
            ) { batch, isLast ->
                accumulated.addAll(batch)
                val sorted = sortEntries(accumulated, mode)
                val items = buildItems(sorted, includeParent, hidden)
                val isFirst = batchIndex++ == 0
                val listing = if (isLast) {
                    Listing(
                        entries = sorted,
                        items = items,
                        sort = mode,
                        hidden = hidden,
                        at = System.currentTimeMillis()
                    )
                } else {
                    null
                }
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (token != loadToken || path != currentPath) return@runOnUiThread
                    cancelLoadingPlaceholder()
                    if (listing != null) {
                        putListing(path, listing)
                    }
                    applyListing(
                        path = path,
                        items = items,
                        focusPosition = focusPosition,
                        preserveCurrent = !isFirst
                    )
                }
            }
            if (!ok) {
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (token != loadToken || path != currentPath) return@runOnUiThread
                    cancelLoadingPlaceholder()
                    loading = false
                    currentItems = emptyList()
                    adapter.submit(emptyList())
                    showStatus(R.string.read_failed, spinning = false)
                }
            }
        }
    }

    /** 用一份已构建好的列表刷新界面；[preserveCurrent] 时保持当前滚动/焦点不跳。 */
    private fun applyListing(
        path: String,
        items: List<FileItem>,
        focusPosition: Int,
        preserveCurrent: Boolean
    ) {
        if (path != currentPath) return
        cancelLoadingPlaceholder()
        val keepFocus = if (preserveCurrent) focusedPath() else null
        val keepScroll = if (preserveCurrent) currentScrollIndex() else 0

        currentItems = items
        adapter.selectionMode = selectionMode
        adapter.submit(items, useDiff = preserveCurrent)
        loading = false

        if (items.isEmpty()) {
            showStatus(R.string.empty_dir, spinning = false)
        } else {
            emptyBox.visibility = View.GONE
        }
        if (!preserveCurrent && items.size > MAX_ENTRIES) {
            AppToast.show(
                activity,
                context.getString(R.string.toast_truncated, MAX_ENTRIES),
                long = true
            )
        }

        if (preserveCurrent) {
            scrollAndFocus(focusPathIndex(keepFocus, keepScroll))
        } else {
            val state = uiStates[path]
            val stateIndex = state?.focusedPath?.let { fp ->
                items.indexOfFirst { it.path == fp }
            } ?: -1
            val scrollIndex = state?.scrollIndex ?: focusPosition
            scrollAndFocus(if (stateIndex >= 0) stateIndex else scrollIndex)
        }
    }

    /** 缓存命中后后台重新列举，只有内容变化时才更新界面。 */
    private fun revalidate(path: String, token: Int) {
        val cached = listings[path] ?: return
        if (System.currentTimeMillis() - cached.at < REVALIDATE_MIN_MS) return
        if (!revalidating.add(path)) return

        val includeParent = upPath() != null
        val mode = sortMode
        val hidden = showHidden
        loadWorker.execute {
            val entries = provider.listRaw(path)
            val fresh = entries?.let {
                val sorted = sortEntries(it, mode)
                Listing(
                    entries = sorted,
                    items = buildItems(sorted, includeParent, hidden),
                    sort = mode,
                    hidden = hidden,
                    at = System.currentTimeMillis()
                )
            }
            activity.runOnUiThread {
                revalidating.remove(path)
                if (fresh == null || token != loadToken || path != currentPath) {
                    return@runOnUiThread
                }
                val unchanged = cached.sort == fresh.sort && cached.hidden == fresh.hidden &&
                    sameEntries(cached.entries, fresh.entries)
                if (unchanged) {
                    listings[path] = fresh
                    return@runOnUiThread
                }
                putListing(path, fresh)
                applyListing(path, fresh.items, 0, preserveCurrent = true)
            }
        }
    }

    private fun putListing(path: String, listing: Listing) {
        listings[path] = listing
        if (listings.size > MAX_CACHED_LISTINGS) {
            val oldest = listings.entries.minByOrNull { it.value.at }?.key ?: return
            listings.remove(oldest)
        }
    }

    /** 排序/隐藏开关变化时就地更新缓存，避免再读一次磁盘。 */
    private fun putListing(path: String, entries: List<FsEntry>, items: List<FileItem>) {
        putListing(
            path,
            Listing(
                entries = entries,
                items = items,
                sort = sortMode,
                hidden = showHidden,
                at = System.currentTimeMillis()
            )
        )
    }

    private fun cancelLoadingPlaceholder() {
        val pending = loadingPlaceholder ?: return
        grid.removeCallbacks(pending)
        loadingPlaceholder = null
    }

    private fun showStatus(resId: Int, spinning: Boolean) {
        emptyText.setText(resId)
        loadingRing.visibility = if (spinning) View.VISIBLE else View.GONE
        emptyBox.visibility = View.VISIBLE
    }

    private fun sameEntries(a: List<FsEntry>, b: List<FsEntry>): Boolean {
        if (a.size != b.size) return false
        for (index in a.indices) {
            val x = a[index]
            val y = b[index]
            if (x.name != y.name || x.path != y.path || x.isDirectory != y.isDirectory ||
                x.size != y.size || x.lastModified != y.lastModified
            ) {
                return false
            }
        }
        return true
    }

    private fun saveUiState(path: String) {
        if (path != currentPath || currentItems.isEmpty()) return
        val manager = grid.layoutManager as? LinearLayoutManager ?: return
        val first = manager.findFirstVisibleItemPosition().coerceAtLeast(0)
        uiStates[path] = UiState(first, focusedPath())
        if (uiStates.size > MAX_UI_STATES) {
            uiStates.remove(uiStates.keys.first())
        }
    }

    private fun focusedPath(): String? {
        val focused = grid.findFocus() ?: return null
        // 焦点可能落在列表本身或格子内部的子视图上，只有格子根视图才有adapter位置
        if (focused === grid || focused.parent !== grid) return null
        val position = grid.getChildAdapterPosition(focused)
        return currentItems.getOrNull(position)?.path
    }

    private fun currentScrollIndex(): Int =
        (grid.layoutManager as? LinearLayoutManager)
            ?.findFirstVisibleItemPosition()
            ?.coerceAtLeast(0) ?: 0

    private fun focusPathIndex(path: String?, fallback: Int): Int {
        if (path != null) {
            val index = currentItems.indexOfFirst { it.path == path }
            if (index >= 0) return index
        }
        return fallback
    }

    private fun scrollAndFocus(index: Int) {
        if (adapter.itemCount == 0) {
            grid.requestFocus()
            return
        }
        val target = index.coerceIn(0, adapter.itemCount - 1)
        grid.scrollToPosition(target)
        focusWhenReady(target, FOCUS_RETRY_COUNT, respectUserFocus = false)
    }

    /** 列表可能还没完成布局；短暂重试后再让列表本身持有焦点。 */
    private fun focusWhenReady(position: Int, attempts: Int, respectUserFocus: Boolean = true) {
        val task = Runnable {
            if (position >= adapter.itemCount) {
                if (attempts > 0) {
                    grid.postDelayed(
                        { focusWhenReady(position, attempts - 1, respectUserFocus) },
                        FOCUS_RETRY_DELAY_MS
                    )
                }
                return@Runnable
            }
            // 用户已经用方向键离开列表时不再抢回焦点
            if (respectUserFocus && initialFocusDone) {
                val focused = rootView.findFocus()
                if (focused != null && !isInGrid(focused)) return@Runnable
            }
            val holder = grid.findViewHolderForAdapterPosition(position)
            if (holder != null) {
                if (holder.itemView.requestFocus()) initialFocusDone = true
            } else if (attempts > 0) {
                grid.scrollToPosition(position)
                focusWhenReady(position, attempts - 1, respectUserFocus)
            } else if (grid.requestFocus()) {
                initialFocusDone = true
            }
        }
        if (attempts == FOCUS_RETRY_COUNT) {
            grid.post(task)
        } else {
            grid.postDelayed(task, FOCUS_RETRY_DELAY_MS)
        }
    }

    private fun isInGrid(view: View): Boolean {
        var node: View? = view
        while (node != null) {
            if (node === grid) return true
            node = node.parent as? View
        }
        return false
    }

    private fun goBack() {
        if (backStack.isEmpty()) return
        val target = backStack.pop()
        forwardStack.push(currentPath)
        navigateTo(target, recordHistory = false)
    }

    private fun goForward() {
        if (forwardStack.isEmpty()) return
        val target = forwardStack.pop()
        backStack.push(currentPath)
        navigateTo(target, recordHistory = false)
    }

    private fun updateHistoryButtons() {
        val canBack = backStack.isNotEmpty()
        backAction.isEnabled = canBack
        backAction.isFocusable = canBack
        backAction.alpha = if (canBack) 1f else 0.3f

        val canForward = forwardStack.isNotEmpty()
        forwardAction.isEnabled = canForward
        forwardAction.isFocusable = canForward
        forwardAction.alpha = if (canForward) 1f else 0.3f
    }

    private fun buildPathbar() {
        pathbar.removeAllViews()
        val root = rootFor(currentPath)
        val segments = ArrayList<Pair<String, String>>()
        if (root != null) {
            segments.add(root.label to root.path)
            val relative = currentPath.removePrefix(root.path).trim('/')
            if (relative.isNotEmpty()) {
                var accumulated = root.path
                relative.split('/').forEach { segment ->
                    accumulated = "$accumulated/$segment"
                    segments.add(segment to accumulated)
                }
            }
        } else {
            segments.add(displayName(currentPath) to currentPath)
        }

        segments.forEachIndexed { index, segment ->
            if (index > 0) pathbar.addView(makePathSeparator())
            val current = index == segments.lastIndex
            val view = makePathSegment(segment.first, current)
            if (!current) view.setOnClickListener { navigateTo(segment.second) }
            FocusScale.apply(view, 1.03f)
            pathbar.addView(view)
        }
    }

    private fun makePathSegment(text: String, current: Boolean): TextView = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setTextColor(context.getColor(if (current) R.color.fm_text else R.color.fm_text_secondary))
        setBackgroundResource(R.drawable.bg_fm_path_segment)
        setPadding(dp(5), dp(2), dp(5), dp(2))
        isFocusable = !current
        isClickable = !current
        if (current) setTypeface(typeface, Typeface.BOLD)
    }

    private fun makePathSeparator(): TextView = TextView(context).apply {
        text = "›"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        setTextColor(context.getColor(R.color.fm_text_tertiary))
        setPadding(dp(1), 0, dp(1), 0)
        isFocusable = false
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    // ---- 列表数据 ----

    private fun sortEntries(entries: List<FsEntry>, mode: SortMode = sortMode): List<FsEntry> =
        entries.sortedWith { a, b ->
            if (a.isDirectory != b.isDirectory) return@sortedWith if (a.isDirectory) -1 else 1
            val primary = when (mode) {
                SortMode.NAME_ASC -> a.name.compareTo(b.name, ignoreCase = true)
                SortMode.NAME_DESC -> b.name.compareTo(a.name, ignoreCase = true)
                SortMode.SIZE_DESC -> b.size.compareTo(a.size)
                SortMode.DATE_DESC -> b.lastModified.compareTo(a.lastModified)
            }
            if (primary != 0) primary else a.name.compareTo(b.name, ignoreCase = true)
        }

    /** 在后台线程构建列表项，避免大目录格式化上千条名称/大小时卡住界面。 */
    private fun buildItems(
        entries: List<FsEntry>,
        includeParent: Boolean,
        hidden: Boolean
    ): List<FileItem> {
        val visible = entries.take(MAX_ENTRIES)
        val items = ArrayList<FileItem>(visible.size + 1)
        if (includeParent) {
            items.add(FileItem(context.getString(R.string.go_parent), "", true, null))
        }
        visible.forEach { entry ->
            if (!hidden && entry.name.startsWith(".")) return@forEach
            items.add(
                FileItem(
                    title = entry.name,
                    subtitle = if (entry.isDirectory) "" else formatSize(entry.size),
                    isDirectory = entry.isDirectory,
                    path = entry.path,
                    kind = if (entry.isDirectory) FileKind.UNSUPPORTED
                    else FileTypes.kindOf(entry.name),
                    selected = selectedPaths.contains(entry.path),
                    lastModified = entry.lastModified
                )
            )
        }
        return items
    }

    // ---- 条目交互 ----

    private fun onItemClick(item: FileItem) {
        if (loading) return
        if (selectionMode) {
            toggleSelection(item)
            return
        }
        when {
            item.path == null -> upPath()?.let(::navigateTo)
            item.isDirectory -> navigateTo(item.path)
            else -> openFile(item.path, item.title)
        }
    }

    private fun onItemLongClick(item: FileItem) {
        if (loading) return
        val path = item.path ?: return
        if (selectionMode) {
            toggleSelection(item)
            return
        }

        val actions = ArrayList<Pair<String, () -> Unit>>(6)
        val kind = if (item.isDirectory) FileKind.UNSUPPORTED else FileTypes.kindOf(item.title)
        if (kind == FileKind.VIDEO || kind == FileKind.AUDIO) {
            actions.add(context.getString(R.string.menu_open_external) to {
                openWithExternalPlayer(path, kind, fallbackToBuiltin = false)
            })
        }
        actions.add(context.getString(R.string.menu_copy) to { setClipboard(listOf(path), cut = false) })
        actions.add(context.getString(R.string.menu_cut) to { setClipboard(listOf(path), cut = true) })
        actions.add(context.getString(R.string.menu_rename) to { showRenameDialog(item, path) })
        actions.add(context.getString(R.string.menu_delete) to { confirmDelete(item, path) })
        if (kind == FileKind.ARCHIVE) {
            actions.add(context.getString(R.string.menu_extract) to { extractArchive(path) })
        }

        LightDialogs.showMenu(context, item.title, actions.map { it.first }) { which ->
            actions[which].second()
        }
    }

    private fun openFile(path: String, name: String) {
        val kind = FileTypes.kindOf(name)
        if ((kind == FileKind.VIDEO || kind == FileKind.AUDIO) && useExternalPlayer) {
            openWithExternalPlayer(path, kind, fallbackToBuiltin = true)
            return
        }
        if (kind == FileKind.ARCHIVE) {
            // 解压会写入当前目录，返回时需要刷新；查看器不会改文件，返回保持原样
            pendingRefresh = true
            StorageUsage.invalidateTrees()
        }
        val target = when (kind) {
            FileKind.ARCHIVE -> runCatching { ArchiveActivity.intent(context, path) }
            FileKind.UNSUPPORTED -> null
            else -> runCatching { ViewerActivity.intent(context, path) }
        }
        if (target == null) {
            AppToast.show(activity, context.getString(R.string.unsupported_file))
            return
        }
        target.onSuccess { context.startActivity(it) }
            .onFailure {
                AppToast.show(activity, context.getString(R.string.load_failed))
            }
    }

    private fun openWithExternalPlayer(
        path: String,
        kind: FileKind,
        fallbackToBuiltin: Boolean
    ) {
        val file = File(path)
        val mime = mediaMimeType(file.name, kind)
        val launched = runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        }.isSuccess

        if (!launched) {
            if (fallbackToBuiltin) {
                runCatching { ViewerActivity.intent(context, path) }
                    .onSuccess { context.startActivity(it) }
                    .onFailure { AppToast.show(activity, context.getString(R.string.load_failed)) }
            } else {
                AppToast.show(activity, context.getString(R.string.no_external_player))
            }
        }
    }

    private fun mediaMimeType(name: String, kind: FileKind): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val resolved = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        if (!resolved.isNullOrBlank()) return resolved
        return if (kind == FileKind.AUDIO) "audio/*" else "video/*"
    }

    // ---- 选择模式 ----

    private fun enterSelectionMode() {
        if (loading) return
        selectionMode = true
        selectedPaths.clear()
        adapter.selectionMode = true
        updateActions()
        adapter.submit(currentItems.map { it.copy(selected = false) })
        AppToast.show(activity, context.getString(R.string.selection_hint))
        // 原焦点所在的普通操作组被隐藏，把焦点交给文件列表，避免焦点落空
        focusAt(0)
    }

    private fun exitSelectionMode() {
        if (!selectionMode) return
        selectionMode = false
        selectedPaths.clear()
        adapter.selectionMode = false
        updateActions()
        adapter.submit(currentItems.map { it.copy(selected = false) })
        focusAt(0)
    }

    private fun toggleSelection(item: FileItem) {
        val path = item.path ?: return
        val nowSelected = if (!selectedPaths.remove(path)) {
            selectedPaths.add(path)
            true
        } else {
            false
        }

        val index = currentItems.indexOfFirst { it.path == path }
        if (index >= 0) {
            val updated = currentItems[index].copy(selected = nowSelected)
            currentItems = currentItems.toMutableList().also { it[index] = updated }
            adapter.updateAt(index, updated)
        }
        updateActions()
    }

    private fun applySelectionToClipboard(cut: Boolean) {
        if (selectedPaths.isEmpty()) return
        setClipboard(selectedPaths.toList(), cut)
        exitSelectionMode()
    }

    private fun confirmDeleteSelected() {
        val paths = selectedPaths.toList()
        if (paths.isEmpty()) return
        LightDialogs.showConfirm(
            context,
            context.getString(R.string.dialog_delete_title),
            context.getString(R.string.dialog_delete_message_multi, paths.size)
        ) {
            exitSelectionMode()
            runOp(deletedPaths = paths) { paths.forEach { FileOps.delete(File(it)) } }
        }
    }

    // ---- 工具栏操作 ----

    private fun setViewMode(mode: ViewMode) {
        if (viewMode == mode) return
        viewMode = mode
        prefs.edit().putString(KEY_VIEW_MODE, mode.name).apply()
        applyLayoutManager()
        navigateTo(currentPath, recordHistory = false)
        val target = if (mode == ViewMode.GRID) gridAction else listAction
        target.post { target.requestFocus() }
    }

    private fun cycleSort() {
        sortMode = when (sortMode) {
            SortMode.NAME_ASC -> SortMode.NAME_DESC
            SortMode.NAME_DESC -> SortMode.SIZE_DESC
            SortMode.SIZE_DESC -> SortMode.DATE_DESC
            SortMode.DATE_DESC -> SortMode.NAME_ASC
        }
        prefs.edit().putString(KEY_SORT, sortMode.name).apply()
        AppToast.show(
            activity,
            context.getString(R.string.toast_sort, context.getString(sortLabelRes()))
        )
        navigateTo(currentPath, recordHistory = false)
        sortAction.post { sortAction.requestFocus() }
    }

    private fun sortLabelRes(): Int = when (sortMode) {
        SortMode.NAME_ASC -> R.string.sort_name_asc
        SortMode.NAME_DESC -> R.string.sort_name_desc
        SortMode.SIZE_DESC -> R.string.sort_size_desc
        SortMode.DATE_DESC -> R.string.sort_date_desc
    }

    private fun showMoreOptions() {
        val isGrid = viewMode == ViewMode.GRID
        val labels = ArrayList<String>(5)
        labels.add(context.getString(if (showHidden) R.string.view_hidden_on else R.string.view_hidden_off))
        labels.add(
            context.getString(
                if (useExternalPlayer) R.string.view_player_external else R.string.view_player_builtin
            )
        )
        if (isGrid) {
            labels.add(context.getString(R.string.view_columns, 4))
            labels.add(context.getString(R.string.view_columns, 5))
            labels.add(context.getString(R.string.view_columns, 6))
        }

        LightDialogs.showMenu(context, context.getString(R.string.action_view), labels) { which ->
            when {
                which == 0 -> {
                    showHidden = !showHidden
                    prefs.edit().putBoolean(KEY_SHOW_HIDDEN, showHidden).apply()
                    navigateTo(currentPath, recordHistory = false)
                }
                which == 1 -> {
                    useExternalPlayer = !useExternalPlayer
                    prefs.edit().putBoolean(KEY_EXTERNAL_PLAYER, useExternalPlayer).apply()
                }
                isGrid && which in 2..4 -> {
                    setColumns(which + 2)
                    navigateTo(currentPath, recordHistory = false)
                }
            }
            moreAction.post { moreAction.requestFocus() }
        }
    }

    private fun setColumns(count: Int) {
        spanCount = count
        prefs.edit().putInt(KEY_COLUMNS, count).apply()
        if (viewMode == ViewMode.GRID) applyLayoutManager()
    }

    private fun updateActions() {
        normalActions.visibility = if (selectionMode) View.GONE else View.VISIBLE
        selectionActions.visibility = if (selectionMode) View.VISIBLE else View.GONE

        gridAction.isSelected = viewMode == ViewMode.GRID
        listAction.isSelected = viewMode == ViewMode.LIST
        gridAction.refreshDrawableState()
        listAction.refreshDrawableState()

        val hasClipboard = clipboardPaths.isNotEmpty()
        pasteAction.isEnabled = hasClipboard
        pasteAction.isFocusable = hasClipboard
        pasteAction.alpha = if (hasClipboard) 1f else 0.3f

        if (selectionMode) {
            val count = selectedPaths.size
            selectionCount.text = context.getString(R.string.selection_count, count)
            listOf(selCopy, selCut, selDelete).forEach { chip ->
                chip.isEnabled = count > 0
                chip.isFocusable = count > 0
                chip.isClickable = count > 0
                chip.alpha = if (count > 0) 1f else 0.35f
            }
        }
    }

    // ---- 文件操作 ----

    private fun setClipboard(paths: List<String>, cut: Boolean) {
        clipboardPaths = paths
        clipboardCut = cut
        updateActions()
        val message = if (paths.size > 1) {
            context.getString(R.string.toast_clipboard_multi, paths.size)
        } else {
            context.getString(if (cut) R.string.toast_cut else R.string.toast_copied)
        }
        AppToast.show(activity, message)
    }

    private fun paste() {
        val sources = clipboardPaths
        if (sources.isEmpty()) return
        val cut = clipboardCut
        val targetDir = File(currentPath)
        runOp(clearClipboard = cut) {
            sources.forEach { sourcePath ->
                val source = File(sourcePath)
                if (!source.exists()) return@forEach
                if (cut) FileOps.move(source, targetDir) else FileOps.copy(source, targetDir)
            }
        }
    }

    private fun showRenameDialog(item: FileItem, path: String) {
        LightDialogs.showText(
            context,
            context.getString(R.string.dialog_rename_title),
            item.title,
            ""
        ) { name ->
            if (name.isNotEmpty() && name != item.title) {
                runOp { FileOps.rename(File(path), name) }
            }
        }
    }

    private fun showNewFolderDialog() {
        LightDialogs.showText(
            context,
            context.getString(R.string.dialog_new_folder_title),
            "",
            context.getString(R.string.hint_name)
        ) { name ->
            if (name.isNotEmpty()) {
                runOp { FileOps.createFolder(File(currentPath), name) }
            }
        }
    }

    private fun confirmDelete(item: FileItem, path: String) {
        LightDialogs.showConfirm(
            context,
            context.getString(R.string.dialog_delete_title),
            context.getString(R.string.dialog_delete_message, item.title)
        ) {
            runOp(deletedPaths = listOf(path)) { FileOps.delete(File(path)) }
        }
    }

    private fun extractArchive(path: String) {
        val archive = File(path)
        val parent = archive.parentFile ?: return
        val dest = FileOps.uniqueTarget(parent, archive.nameWithoutExtension)
        AppToast.show(activity, context.getString(R.string.archive_extracting))
        worker.execute {
            val result = runCatching { ZipArchive.extractAll(archive, dest) }
            activity.runOnUiThread {
                result.onSuccess { written ->
                    StorageUsage.invalidateTrees()
                    AppToast.show(
                        activity,
                        context.getString(R.string.archive_extracted, written, dest.name),
                        long = true
                    )
                }.onFailure { error ->
                    AppToast.show(
                        activity,
                        error.message ?: context.getString(R.string.load_failed),
                        long = true
                    )
                }
                navigateTo(currentPath, recordHistory = false)
            }
        }
    }

    private fun runOp(
        clearClipboard: Boolean = false,
        deletedPaths: List<String> = emptyList(),
        invalidateAnalysis: Boolean = true,
        block: () -> Unit
    ) {
        AppToast.show(activity, context.getString(R.string.toast_working))
        worker.execute {
            val failure = runCatching { block() }.exceptionOrNull()
            when {
                failure != null -> {
                    if (deletedPaths.isNotEmpty() || invalidateAnalysis) {
                        StorageUsage.invalidateTrees()
                    }
                }
                deletedPaths.isNotEmpty() -> StorageUsage.onDeleted(deletedPaths)
                invalidateAnalysis -> StorageUsage.invalidateTrees()
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val affectedDirs = clipboardPaths.mapNotNull { File(it).parent } +
                    deletedPaths.mapNotNull { File(it).parent }
                if (failure == null) {
                    if (clearClipboard) {
                        clipboardPaths = emptyList()
                        clipboardCut = false
                    }
                    AppToast.show(activity, context.getString(R.string.toast_done))
                } else {
                    AppToast.show(
                        activity,
                        failure.message ?: context.getString(R.string.load_failed),
                        long = true
                    )
                }
                updateActions()
                saveUiState(currentPath)
                listings.keys.removeAll { it == currentPath || it in affectedDirs }
                navigateTo(currentPath, recordHistory = false)
            }
        }
    }

    private fun focusAt(position: Int) {
        if (adapter.itemCount == 0) {
            grid.requestFocus()
            return
        }
        val target = position.coerceIn(0, adapter.itemCount - 1)
        grid.scrollToPosition(target)
        focusWhenReady(target, FOCUS_RETRY_COUNT, respectUserFocus = false)
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes / 1024.0
        var index = 0
        while (value >= 1024.0 && index < units.lastIndex) {
            value /= 1024.0
            index++
        }
        return String.format(Locale.US, "%.1f %s", value, units[index])
    }

    private companion object {
        const val PREFS = "filemanager"
        const val KEY_SHOW_HIDDEN = "show_hidden"
        const val KEY_EXTERNAL_PLAYER = "use_external_player"
        const val KEY_COLUMNS = "columns"
        const val KEY_VIEW_MODE = "view_mode"
        const val KEY_SORT = "sort_mode"
        const val DEFAULT_COLUMNS = 5
        const val MAX_ENTRIES = 5000
        const val REVALIDATE_MIN_MS = 5000L
        const val MAX_CACHED_LISTINGS = 40
        const val MAX_UI_STATES = 100
        /** 读取很快的目录不显示加载占位，避免一帧空白闪烁。 */
        const val LOADING_PLACEHOLDER_DELAY_MS = 140L
        const val FOCUS_RETRY_COUNT = 4
        const val FOCUS_RETRY_DELAY_MS = 40L
    }
}
