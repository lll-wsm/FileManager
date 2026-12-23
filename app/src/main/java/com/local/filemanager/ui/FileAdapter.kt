package com.local.filemanager.ui

import android.graphics.Outline
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.local.filemanager.R
import com.local.filemanager.fs.FileKind

enum class ViewMode {
    GRID,
    LIST
}

/** 网格或列表里的一格。path 为 null 表示「上一级」。 */
data class FileItem(
    val title: String,
    val subtitle: String,
    val isDirectory: Boolean,
    val path: String?,
    val kind: FileKind = FileKind.UNSUPPORTED,
    val selected: Boolean = false,
    val lastModified: Long = 0L
)

class FileAdapter(
    private val onClick: (FileItem) -> Unit,
    private val onLongClick: (FileItem) -> Unit
) : RecyclerView.Adapter<FileAdapter.Holder>() {

    var viewMode: ViewMode = ViewMode.GRID
    /** 网格列数，用于判断首行并设置向上焦点。 */
    var columns: Int = 5
    /** 选择模式下普通操作组被隐藏，首行向上改指向「取消」。 */
    var selectionMode: Boolean = false

    private val items = ArrayList<FileItem>()

    fun submit(list: List<FileItem>, useDiff: Boolean = false) {
        if (!useDiff || items.isEmpty() || list.isEmpty()) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
            return
        }
        val oldList = ArrayList(items)
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = list.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldList[oldPos].path == list[newPos].path
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldList[oldPos] == list[newPos]
        })
        items.clear()
        items.addAll(list)
        diff.dispatchUpdatesTo(this)
    }

    /** 只刷新一格，用于选择模式下切换勾选，避免整表重绘丢焦点。 */
    fun updateAt(position: Int, item: FileItem) {
        if (position !in items.indices) return
        items[position] = item
        notifyItemChanged(position)
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = viewMode.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val layout = if (viewType == ViewMode.LIST.ordinal) {
            R.layout.item_file_list
        } else {
            R.layout.item_file
        }
        return Holder(LayoutInflater.from(parent.context).inflate(layout, parent, false))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position], position)
    }

    override fun onViewRecycled(holder: Holder) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    inner class Holder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val isList = itemView.findViewById<TextView>(R.id.kind) != null
        private val icon: ImageView = itemView.findViewById(R.id.icon)
        private val videoBadge: View? = itemView.findViewById(R.id.video_badge)
        private val name: TextView = itemView.findViewById(R.id.name)
        private val dateView: TextView? = itemView.findViewById(R.id.date)
        private val sizeView: TextView? = itemView.findViewById(R.id.size)
        private val kindView: TextView? = itemView.findViewById(R.id.kind)
        private val check: ImageView = itemView.findViewById(R.id.check)

        init {
            FocusScale.apply(itemView, if (isList) 1f else 1.03f)
            if (!isList) {
                val radius = 8f * itemView.resources.displayMetrics.density
                icon.clipToOutline = true
                icon.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, radius)
                    }
                }
            }
        }

        fun bind(item: FileItem, position: Int) {
            name.text = item.title
            val showThumb = !isList && item.path != null && !item.isDirectory &&
                (item.kind == FileKind.IMAGE || item.kind == FileKind.VIDEO)
            if (showThumb) {
                ThumbnailLoader.load(icon, item.path!!, item.kind)
                videoBadge?.visibility = if (item.kind == FileKind.VIDEO) View.VISIBLE else View.GONE
            } else {
                ThumbnailLoader.clear(icon)
                icon.setImageResource(iconFor(item))
                videoBadge?.visibility = View.GONE
            }

            dateView?.text = if (item.lastModified > 0L) {
                DateFormats.formatFull(item.lastModified)
            } else {
                "—"
            }
            sizeView?.text = if (item.isDirectory || item.subtitle.isEmpty()) "—" else item.subtitle
            kindView?.text = kindLabel(item.kind, item.isDirectory)
            check.visibility = if (item.selected) View.VISIBLE else View.GONE

            // 首行向上回到工具栏；其余行交给几何寻路在网格内移动。
            val topRow = if (viewMode == ViewMode.GRID) position < columns else position == 0
            val topTarget = if (selectionMode) R.id.action_sel_cancel else R.id.action_grid
            itemView.nextFocusUpId = if (topRow) topTarget else View.NO_ID

            itemView.setOnClickListener { onClick(item) }
            itemView.setOnLongClickListener {
                if (item.path != null) onLongClick(item)
                true
            }
        }

        fun recycle() {
            ThumbnailLoader.clear(icon)
        }

        private fun kindLabel(kind: FileKind, isDirectory: Boolean): String {
            val res = when {
                isDirectory -> R.string.kind_folder
                kind == FileKind.IMAGE -> R.string.kind_image
                kind == FileKind.VIDEO -> R.string.kind_video
                kind == FileKind.AUDIO -> R.string.kind_audio
                kind == FileKind.TEXT -> R.string.kind_doc
                kind == FileKind.ARCHIVE -> R.string.kind_archive
                else -> R.string.kind_file
            }
            return itemView.context.getString(res)
        }
    }
}

/** 目录用 macOS 文件夹图标，文件按类型区分。 */
private fun iconFor(item: FileItem): Int = when {
    item.path == null -> R.drawable.ic_fm_folder_up
    item.isDirectory -> R.drawable.ic_fm_folder
    else -> when (item.kind) {
        FileKind.IMAGE -> R.drawable.ic_fm_file_image
        FileKind.VIDEO -> R.drawable.ic_fm_file_video
        FileKind.AUDIO -> R.drawable.ic_fm_file_audio
        FileKind.TEXT -> R.drawable.ic_fm_file_doc
        FileKind.ARCHIVE -> R.drawable.ic_fm_file_archive
        FileKind.UNSUPPORTED -> R.drawable.ic_fm_file
    }
}
