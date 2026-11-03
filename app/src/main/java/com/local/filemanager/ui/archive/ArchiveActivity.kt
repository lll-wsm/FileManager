package com.local.filemanager.ui.archive

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.local.filemanager.R
import com.local.filemanager.fs.FileOps
import com.local.filemanager.fs.FileKind
import com.local.filemanager.fs.FileTypes
import com.local.filemanager.fs.ZipArchive
import com.local.filemanager.ui.FileAdapter
import com.local.filemanager.ui.FileItem
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** 只读浏览 zip 内容，可整体解压到压缩包所在目录。 */
class ArchiveActivity : ComponentActivity() {

    private lateinit var archive: File
    private var currentDir: String = ""

    private val adapter = FileAdapter(::onItemClick) { /* 包内不提供文件菜单 */ }
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var grid: RecyclerView
    private lateinit var nameView: TextView
    private lateinit var pathView: TextView
    private lateinit var emptyView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent.getStringExtra(EXTRA_PATH)
        if (path.isNullOrEmpty()) {
            finish()
            return
        }
        archive = File(path)
        if (!archive.isFile) {
            toast(R.string.archive_open_failed)
            finish()
            return
        }

        setContentView(R.layout.activity_archive)
        grid = findViewById(R.id.archive_grid)
        nameView = findViewById(R.id.archive_name)
        pathView = findViewById(R.id.archive_path)
        emptyView = findViewById(R.id.archive_empty)

        nameView.text = archive.name
        grid.layoutManager = GridLayoutManager(this, SPAN_COUNT)
        grid.adapter = adapter
        grid.itemAnimator = null
        grid.setHasFixedSize(true)

        findViewById<View>(R.id.action_extract).setOnClickListener { extract() }

        onBackPressedDispatcher.addCallback(this) {
            if (currentDir.isNotEmpty()) navigateTo(parentOf(currentDir)) else finish()
        }

        navigateTo("")
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun onItemClick(item: FileItem) {
        val path = item.path ?: return
        if (item.isDirectory) {
            navigateTo(if (path.endsWith("/")) path else "$path/")
        } else {
            Toast.makeText(this, R.string.archive_file_hint, Toast.LENGTH_SHORT).show()
        }
    }

    private fun navigateTo(dir: String) {
        currentDir = dir
        pathView.text = if (dir.isEmpty()) getString(R.string.archive_root) else dir

        val items = runCatching { ZipArchive.listLevel(archive, dir) }.getOrNull()
        val rows = items.orEmpty().map { entry ->
            FileItem(
                title = entry.name,
                subtitle = if (entry.isDirectory) "" else formatSize(entry.size),
                isDirectory = entry.isDirectory,
                path = entry.path,
                kind = if (entry.isDirectory) FileKind.UNSUPPORTED
                else FileTypes.kindOf(entry.name)
            )
        }
        adapter.submit(rows)

        emptyView.text = getString(
            if (items == null) R.string.archive_open_failed else R.string.empty_dir
        )
        emptyView.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE

        focusFirst()
    }

    private fun parentOf(dir: String): String {
        val trimmed = dir.trimEnd('/')
        val slash = trimmed.lastIndexOf('/')
        return if (slash < 0) "" else trimmed.substring(0, slash + 1)
    }

    private fun extract() {
        val parent = archive.parentFile ?: run {
            toast(R.string.load_failed)
            return
        }
        val dest = FileOps.uniqueTarget(parent, archive.nameWithoutExtension)
        Toast.makeText(this, R.string.archive_extracting, Toast.LENGTH_SHORT).show()

        worker.execute {
            val result = runCatching { ZipArchive.extractAll(archive, dest) }
            runOnUiThread {
                result.onSuccess { written ->
                    Toast.makeText(
                        this,
                        getString(R.string.archive_extracted, written, dest.name),
                        Toast.LENGTH_LONG
                    ).show()
                    setResult(RESULT_OK)
                }.onFailure { error ->
                    Toast.makeText(
                        this,
                        error.message ?: getString(R.string.load_failed),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun focusFirst() {
        grid.post {
            val holder = grid.findViewHolderForAdapterPosition(0)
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

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val EXTRA_PATH = "path"
        private const val SPAN_COUNT = 4

        fun intent(context: Context, path: String): Intent =
            Intent(context, ArchiveActivity::class.java).putExtra(EXTRA_PATH, path)
    }
}
