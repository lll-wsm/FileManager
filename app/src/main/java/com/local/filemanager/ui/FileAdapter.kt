package com.local.filemanager.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.local.filemanager.R
import com.local.filemanager.fs.FileKind

/** 网格里的一格。path 为 null 表示「上一级」。 */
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

    private val items = ArrayList<FileItem>()

    fun submit(list: List<FileItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    /** 只刷新一格，用于选择模式下切换勾选，避免整表重绘丢焦点。 */
    fun updateAt(position: Int, item: FileItem) {
        if (position !in items.indices) return
        items[position] = item
        notifyItemChanged(position)
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_file, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position], onClick, onLongClick)
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon: ImageView = view.findViewById(R.id.icon)
        private val name: TextView = view.findViewById(R.id.name)
        private val subtitle: TextView = view.findViewById(R.id.subtitle)
        private val check: ImageView = view.findViewById(R.id.check)

        fun bind(
            item: FileItem,
            onClick: (FileItem) -> Unit,
            onLongClick: (FileItem) -> Unit
        ) {
            name.text = item.title
            subtitle.text = item.subtitle
            subtitle.visibility = if (item.subtitle.isEmpty()) View.GONE else View.VISIBLE
            check.visibility = if (item.selected) View.VISIBLE else View.GONE
            itemView.setBackgroundResource(
                if (item.selected) R.drawable.bg_tile_selected else R.drawable.bg_tile
            )

            val path = item.path
            if (path != null && (item.kind == FileKind.IMAGE || item.kind == FileKind.VIDEO)) {
                ThumbnailLoader.load(icon, path, item.kind)
            } else {
                ThumbnailLoader.clear(icon)
                icon.setImageResource(iconFor(item))
            }

            itemView.setOnClickListener { onClick(item) }
            itemView.setOnLongClickListener {
                // 「上一级」没有可执行的操作
                if (item.path != null) onLongClick(item)
                true
            }
        }
    }
}

/** 目录用文件夹图标，文件按类型区分。 */
private fun iconFor(item: FileItem): Int = when {
    item.isDirectory -> R.drawable.ic_folder
    else -> when (item.kind) {
        FileKind.IMAGE -> R.drawable.ic_image
        FileKind.VIDEO -> R.drawable.ic_video
        FileKind.AUDIO -> R.drawable.ic_audio
        FileKind.TEXT -> R.drawable.ic_text
        FileKind.ARCHIVE -> R.drawable.ic_archive
        FileKind.UNSUPPORTED -> R.drawable.ic_file
    }
}
