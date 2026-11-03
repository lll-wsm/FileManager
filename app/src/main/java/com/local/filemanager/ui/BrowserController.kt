package com.local.filemanager.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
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
import com.local.filemanager.fs.ZipArchive
import com.local.filemanager.ui.archive.ArchiveActivity
import com.local.filemanager.ui.viewer.ViewerActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class BrowserController(
    private val activity: Activity,
    parent: ViewGroup
) {

    private val context: Context = activity
    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val provider = LocalFsProvider()
    private val roots = Storages.list(context)
    private val rootPaths = roots.map { it.path }.toSet()
    private val adapter = FileAdapter(::onItemClick, ::onItemLongClick)
    private val worker = Executors.newSingleThreadExecutor()

    private val rootView: View =
        LayoutInflater.from(context).inflate(R.layout.view_browser, parent, false)

    private val titleView: TextView = rootView.findViewById(R.id.folder_title)
    private val pathView: TextView = rootView.findViewById(R.id.path)
    private val emptyView: TextView = rootView.findViewById(R.id.empty)
    private val chipsRow: LinearLayout = rootView.findViewById(R.id.chips)
    private val grid: RecyclerView = rootView.findViewById(R.id.file_grid)

    private val normalActions: View = rootView.findViewById(R.id.normal_actions)
    private val selectionActions: View = rootView.findViewById(R.id.selection_actions)
    private val selectionCount: TextView = rootView.findViewById(R.id.selection_count)

    private val viewAction: TextView = rootView.findViewById(R.id.action_view)
    private val newFolderAction: TextView = rootView.findViewById(R.id.action_new_folder)
    private val pasteAction: TextView = rootView.findViewById(R.id.action_paste)
    private val selectAction: TextView = rootView.findViewById(R.id.action_select)

    private val selCopy: TextView = rootView.findViewById(R.id.action_sel_copy)
    private val selCut: TextView = rootView.findViewById(R.id.action_sel_cut)
    private val selDelete: TextView = rootView.findViewById(R.id.action_sel_delete)
    private val selCancel: TextView = rootView.findViewById(R.id.action_sel_cancel)

    private val chipViews = HashMap<String, TextView>()
    private var currentPath: String = roots.firstOrNull()?.path ?: "/"
    private var showHidden: Boolean = prefs.getBoolean(KEY_SHOW_HIDDEN, false)
    private var spanCount: Int = prefs.getInt(KEY_COLUMNS, DEFAULT_COLUMNS)
    private var viewMode: ViewMode = runCatching {
        ViewMode.valueOf(prefs.getString(KEY_VIEW_MODE, ViewMode.GRID.name) ?: ViewMode.GRID.name)
    }.getOrDefault(ViewMode.GRID)

    private var clipboardPaths: List<String> = emptyList()
    private var clipboardCut: Boolean = false

    private var selectionMode: Boolean = false
    private val selectedPaths = LinkedHashSet<String>()
    private var currentItems: List<FileItem> = emptyList()

    fun view(): View = rootView

    fun attach() {
        updateLayoutManager()
        grid.adapter = adapter
        grid.itemAnimator = null
        grid.setHasFixedSize(true)

        viewAction.setOnClickListener { showViewOptions() }
        newFolderAction.setOnClickListener { showNewFolderDialog() }
        pasteAction.setOnClickListener { paste() }
        selectAction.setOnClickListener { enterSelectionMode() }

        selCopy.setOnClickListener { applySelectionToClipboard(cut = false) }
        selCut.setOnClickListener { applySelectionToClipboard(cut = true) }
        selDelete.setOnClickListener { confirmDeleteSelected() }
        selCancel.setOnClickListener { exitSelectionMode() }

        buildChips()
        updateActions()

        listOf(
            viewAction, newFolderAction, pasteAction, selectAction,
            selCopy, selCut, selDelete, selCancel
        ).forEach { it.applyFocusScale(1.08f) }

        navigateTo(currentPath)
    }

    private fun View.applyFocusScale(scale: Float = 1.08f) {
        setOnFocusChangeListener { v, hasFocus ->
            val s = if (hasFocus) scale else 1.0f
            val z = if (hasFocus) 4f else 0f
            v.animate()
                .scaleX(s)
                .scaleY(s)
                .translationZ(z)
                .setDuration(120)
                .start()
        }
    }

    private fun updateLayoutManager() {
        adapter.viewMode = viewMode
        grid.layoutManager = if (viewMode == ViewMode.LIST) {
            LinearLayoutManager(context)
        } else {
            GridLayoutManager(context, spanCount)
        }
    }

    fun release() {
        worker.shutdownNow()
    }

    /** 重新读取当前目录，用于从查看器或解压返回后刷新列表。 */
    fun refresh() {
        if (selectionMode) return
        val manager = grid.layoutManager as? LinearLayoutManager
        val position = manager?.findFirstVisibleItemPosition() ?: 0
        navigateTo(currentPath, focusPosition = position)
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

    private fun upPath(): String? =
        if (rootPaths.contains(currentPath)) null else provider.parentOf(currentPath)

    private fun navigateTo(path: String, focusPosition: Int = 0) {
        currentPath = path
        val root = roots.firstOrNull { path == it.path || path.startsWith("${it.path}/") }
        if (root != null && path == root.path) {
            titleView.text = root.label
            pathView.text = ""
            pathView.visibility = View.GONE
        } else if (root != null) {
            titleView.text = root.label
            val sub = path.removePrefix(root.path).trim('/')
            pathView.text = "›  " + sub.replace("/", "  ›  ")
            pathView.visibility = View.VISIBLE
        } else {
            titleView.text = displayName(path)
            pathView.text = path
            pathView.visibility = View.VISIBLE
        }

        val loaded = provider.list(path)
        val items = buildItems(loaded)
        currentItems = items
        adapter.submit(items)

        emptyView.text = context.getString(
            if (loaded == null) R.string.read_failed else R.string.empty_dir
        )
        emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE

        updateChips()
        updateActions()
        focusAt(focusPosition)
    }

    private fun displayName(path: String): String {
        val root = roots.firstOrNull { path == it.path || path.startsWith("${it.path}/") }
        if (root != null && path == root.path) return root.label
        if (root != null) return path.removePrefix(root.path).trim('/').substringAfterLast('/')
        return path.substringAfterLast('/').ifEmpty { path }
    }

    private fun buildItems(loaded: List<FsEntry>?): List<FileItem> {
        val items = ArrayList<FileItem>(loaded?.size?.plus(1) ?: 1)
        val up = upPath()
        if (up != null) {
            items.add(FileItem("..", context.getString(R.string.go_parent), true, null))
        }
        loaded?.forEach { entry ->
            if (!showHidden && entry.name.startsWith(".")) return@forEach
            val sub = if (entry.isDirectory) {
                formatDate(entry.lastModified).take(10)
            } else {
                formatSize(entry.size)
            }
            items.add(
                FileItem(
                    title = entry.name,
                    subtitle = sub,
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

    private fun onItemClick(item: FileItem) {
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
        val path = item.path ?: return
        if (selectionMode) {
            toggleSelection(item)
            return
        }

        val actions = ArrayList<Pair<String, () -> Unit>>(5)
        actions.add(context.getString(R.string.menu_copy) to { setClipboard(listOf(path), cut = false) })
        actions.add(context.getString(R.string.menu_cut) to { setClipboard(listOf(path), cut = true) })
        actions.add(context.getString(R.string.menu_rename) to { showRenameDialog(item, path) })
        actions.add(context.getString(R.string.menu_delete) to { confirmDelete(item, path) })
        if (FileTypes.kindOf(item.title) == FileKind.ARCHIVE) {
            actions.add(context.getString(R.string.menu_extract) to { extractArchive(path) })
        }

        AlertDialog.Builder(context, DIALOG_THEME)
            .setTitle(item.title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .show()
    }

    private fun openFile(path: String, name: String) {
        val target = when (FileTypes.kindOf(name)) {
            FileKind.ARCHIVE -> runCatching { ArchiveActivity.intent(context, path) }
            FileKind.UNSUPPORTED -> null
            else -> runCatching { ViewerActivity.intent(context, path) }
        }
        if (target == null) {
            Toast.makeText(context, R.string.unsupported_file, Toast.LENGTH_SHORT).show()
            return
        }
        target.onSuccess { context.startActivity(it) }
            .onFailure {
                Toast.makeText(context, R.string.load_failed, Toast.LENGTH_SHORT).show()
            }
    }

    // ---- 选择模式 ----

    private fun enterSelectionMode() {
        selectionMode = true
        selectedPaths.clear()
        updateActions()
        adapter.submit(currentItems.map { it.copy(selected = false) })
        Toast.makeText(context, R.string.selection_hint, Toast.LENGTH_SHORT).show()
    }

    private fun exitSelectionMode() {
        if (!selectionMode) return
        selectionMode = false
        selectedPaths.clear()
        updateActions()
        adapter.submit(currentItems.map { it.copy(selected = false) })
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
        AlertDialog.Builder(context, DIALOG_THEME)
            .setTitle(R.string.dialog_delete_title)
            .setMessage(context.getString(R.string.dialog_delete_message_multi, paths.size))
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                exitSelectionMode()
                runOp { paths.forEach { FileOps.delete(File(it)) } }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    // ---- 视图选项 ----

    private fun showViewOptions() {
        val isGrid = viewMode == ViewMode.GRID
        val labels = if (isGrid) {
            arrayOf(
                context.getString(
                    if (showHidden) R.string.view_hidden_on else R.string.view_hidden_off
                ),
                context.getString(R.string.view_mode_to_list),
                context.getString(R.string.view_columns, 4),
                context.getString(R.string.view_columns, 5),
                context.getString(R.string.view_columns, 6)
            )
        } else {
            arrayOf(
                context.getString(
                    if (showHidden) R.string.view_hidden_on else R.string.view_hidden_off
                ),
                context.getString(R.string.view_mode_to_grid)
            )
        }

        AlertDialog.Builder(context, DIALOG_THEME)
            .setTitle(R.string.action_view)
            .setItems(labels) { _, which ->
                when {
                    which == 0 -> {
                        showHidden = !showHidden
                        prefs.edit().putBoolean(KEY_SHOW_HIDDEN, showHidden).apply()
                    }
                    which == 1 -> {
                        viewMode = if (isGrid) ViewMode.LIST else ViewMode.GRID
                        prefs.edit().putString(KEY_VIEW_MODE, viewMode.name).apply()
                        updateLayoutManager()
                    }
                    isGrid && which == 2 -> setColumns(4)
                    isGrid && which == 3 -> setColumns(5)
                    isGrid && which == 4 -> setColumns(6)
                }
                navigateTo(currentPath)
                viewAction.post { viewAction.requestFocus() }
            }
            .show()
    }

    private fun setColumns(count: Int) {
        spanCount = count
        prefs.edit().putInt(KEY_COLUMNS, count).apply()
        if (viewMode == ViewMode.GRID) {
            grid.layoutManager = GridLayoutManager(context, count)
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
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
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
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(item.title)
            setSelection(item.title.length)
        }
        showTextDialog(R.string.dialog_rename_title, input) { name ->
            if (name.isNotEmpty() && name != item.title) {
                runOp { FileOps.rename(File(path), name) }
            }
        }
    }

    private fun showNewFolderDialog() {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = context.getString(R.string.hint_name)
        }
        showTextDialog(R.string.dialog_new_folder_title, input) { name ->
            if (name.isNotEmpty()) {
                runOp { FileOps.createFolder(File(currentPath), name) }
            }
        }
    }

    private fun showTextDialog(titleRes: Int, input: EditText, onConfirm: (String) -> Unit) {
        val container = FrameLayout(context).apply {
            setPadding(56, 16, 56, 0)
            addView(
                input,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        AlertDialog.Builder(context, DIALOG_THEME)
            .setTitle(titleRes)
            .setView(container)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                onConfirm(input.text.toString().trim())
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun confirmDelete(item: FileItem, path: String) {
        AlertDialog.Builder(context, DIALOG_THEME)
            .setTitle(R.string.dialog_delete_title)
            .setMessage(context.getString(R.string.dialog_delete_message, item.title))
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                runOp { FileOps.delete(File(path)) }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun extractArchive(path: String) {
        val archive = File(path)
        val parent = archive.parentFile ?: return
        val dest = FileOps.uniqueTarget(parent, archive.nameWithoutExtension)
        Toast.makeText(context, R.string.archive_extracting, Toast.LENGTH_SHORT).show()
        worker.execute {
            val result = runCatching { ZipArchive.extractAll(archive, dest) }
            activity.runOnUiThread {
                result.onSuccess { written ->
                    Toast.makeText(
                        context,
                        context.getString(R.string.archive_extracted, written, dest.name),
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure { error ->
                    Toast.makeText(
                        context,
                        error.message ?: context.getString(R.string.load_failed),
                        Toast.LENGTH_LONG
                    ).show()
                }
                navigateTo(currentPath)
            }
        }
    }

    private fun runOp(clearClipboard: Boolean = false, block: () -> Unit) {
        Toast.makeText(context, R.string.toast_working, Toast.LENGTH_SHORT).show()
        worker.execute {
            val failure = runCatching { block() }.exceptionOrNull()
            activity.runOnUiThread {
                if (failure == null) {
                    if (clearClipboard) {
                        clipboardPaths = emptyList()
                        clipboardCut = false
                    }
                    Toast.makeText(context, R.string.toast_done, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(
                        context,
                        failure.message ?: context.getString(R.string.load_failed),
                        Toast.LENGTH_LONG
                    ).show()
                }
                updateActions()
                navigateTo(currentPath)
            }
        }
    }

    private fun updateActions() {
        normalActions.visibility = if (selectionMode) View.GONE else View.VISIBLE
        selectionActions.visibility = if (selectionMode) View.VISIBLE else View.GONE

        val hasClipboard = clipboardPaths.isNotEmpty()
        pasteAction.isEnabled = hasClipboard
        pasteAction.isFocusable = hasClipboard
        pasteAction.isClickable = hasClipboard
        pasteAction.alpha = if (hasClipboard) 1f else 0.35f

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

    private fun buildChips() {
        chipsRow.removeAllViews()
        chipViews.clear()
        roots.forEachIndexed { index, root ->
            val chip = LayoutInflater.from(context)
                .inflate(R.layout.item_chip, chipsRow, false) as TextView
            val disk = File(root.path)
            val total = disk.totalSpace
            val free = disk.usableSpace
            val label = if (total > 0L) {
                val used = (total - free).coerceAtLeast(0L)
                "${root.label} (${formatSize(used)} / ${formatSize(total)})"
            } else {
                root.label
            }
            chip.text = label
            chip.setOnClickListener { navigateTo(root.path) }
            chip.applyFocusScale(1.08f)
            chip.nextFocusUpId = R.id.action_view
            if (index == roots.size - 1) {
                chip.nextFocusRightId = R.id.action_view
            }
            chipsRow.addView(chip)
            chipViews[root.path] = chip
        }
    }

    private fun updateChips() {
        chipViews.forEach { (path, chip) ->
            val selected = currentPath == path || currentPath.startsWith("$path/")
            chip.setBackgroundResource(
                if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip
            )
            chip.setTextColor(
                context.getColor(if (selected) R.color.chip_selected_text else R.color.text_primary)
            )
        }
    }

    private fun focusAt(position: Int) {
        grid.post {
            if (adapter.itemCount == 0) {
                grid.requestFocus()
                return@post
            }
            val target = position.coerceIn(0, adapter.itemCount - 1)
            grid.scrollToPosition(target)
            val holder = grid.findViewHolderForAdapterPosition(target)
            if (holder != null) holder.itemView.requestFocus() else grid.requestFocus()
        }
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

    private fun formatDate(millis: Long): String {
        if (millis <= 0L) return ""
        return dateFormat.get()?.format(Date(millis)) ?: ""
    }

    private companion object {
        const val PREFS = "filemanager"
        const val KEY_SHOW_HIDDEN = "show_hidden"
        const val KEY_COLUMNS = "columns"
        const val KEY_VIEW_MODE = "view_mode"
        const val DEFAULT_COLUMNS = 5
        const val DIALOG_THEME = android.R.style.Theme_Material_Dialog_Alert

        val dateFormat = ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        }
    }
}
