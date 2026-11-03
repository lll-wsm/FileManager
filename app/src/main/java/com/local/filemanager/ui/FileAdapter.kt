package com.local.filemanager.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.local.filemanager.R
import com.local.filemanager.fs.FileKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    override fun getItemViewType(position: Int): Int = viewMode.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val layoutRes = if (viewType == ViewMode.LIST.ordinal) {
            R.layout.item_file_list
        } else {
            R.layout.item_file
        }
        val view = LayoutInflater.from(parent.context).inflate(layoutRes, parent, false)
        return Holder(view, isList = viewType == ViewMode.LIST.ordinal)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position], onClick, onLongClick)
    }

    override fun onViewRecycled(holder: Holder) {
        super.onViewRecycled(holder)
        holder.resetFocusEffect()
    }

    class Holder(view: View, private val isList: Boolean) : RecyclerView.ViewHolder(view) {
        private val icon: ImageView = view.findViewById(R.id.icon)
        private val name: TextView = view.findViewById(R.id.name)
        private val subtitle: TextView = view.findViewById(R.id.subtitle)
        private val check: ImageView = view.findViewById(R.id.check)
        private val dateView: TextView? = view.findViewById(R.id.date)
        private val thumbFrame: View? = view.findViewById(R.id.thumb_frame)
        private val thumbImage: ImageView? = view.findViewById(R.id.thumb_image)
        private val badge: TextView? = view.findViewById(R.id.badge)

        init {
            itemView.setOnFocusChangeListener { v, hasFocus ->
                val targetScale = if (hasFocus) (if (isList) 1.02f else 1.06f) else 1.0f
                val targetZ = if (hasFocus) 8f else 0f
                v.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .translationZ(targetZ)
                    .setDuration(120)
                    .start()
            }
        }

        fun resetFocusEffect() {
            itemView.animate().cancel()
            itemView.scaleX = 1f
            itemView.scaleY = 1f
            itemView.translationZ = 0f
        }

        fun bind(
            item: FileItem,
            onClick: (FileItem) -> Unit,
            onLongClick: (FileItem) -> Unit
        ) {
            name.text = item.title
            subtitle.text = item.subtitle
            subtitle.visibility = if (item.subtitle.isEmpty()) View.GONE else View.VISIBLE
            dateView?.let { dv ->
                dv.text = formatDate(item.lastModified)
                dv.visibility = if (item.lastModified > 0L) View.VISIBLE else View.GONE
            }
            check.visibility = if (item.selected) View.VISIBLE else View.GONE

            val bgRes = when {
                isList -> if (item.selected) R.drawable.bg_tile_list_selected else R.drawable.bg_tile_list
                else -> if (item.selected) R.drawable.bg_tile_selected else R.drawable.bg_tile
            }
            itemView.setBackgroundResource(bgRes)

            val path = item.path
            val isMedia = path != null && (item.kind == FileKind.IMAGE || item.kind == FileKind.VIDEO)

            if (!isList && thumbFrame != null && thumbImage != null) {
                if (isMedia) {
                    thumbFrame.visibility = View.VISIBLE
                    icon.visibility = View.GONE
                    badge?.visibility = View.VISIBLE
                    badge?.text = if (item.kind == FileKind.VIDEO) "视频" else "图片"
                    ThumbnailLoader.clear(icon)
                    ThumbnailLoader.load(thumbImage, path!!, item.kind)
                } else {
                    thumbFrame.visibility = View.GONE
                    icon.visibility = View.VISIBLE
                    badge?.visibility = View.GONE
                    ThumbnailLoader.clear(thumbImage)
                    ThumbnailLoader.clear(icon)
                    icon.setImageResource(iconFor(item))
                }
            } else {
                thumbFrame?.visibility = View.GONE
                icon.visibility = View.VISIBLE
                badge?.visibility = View.GONE
                if (isMedia) {
                    ThumbnailLoader.load(icon, path!!, item.kind)
                } else {
                    ThumbnailLoader.clear(icon)
                    icon.setImageResource(iconFor(item))
                }
            }

            itemView.setOnClickListener { onClick(item) }
            itemView.setOnLongClickListener {
                // 「上一级」没有可执行的操作
                if (item.path != null) onLongClick(item)
                true
            }
        }
    }

    companion object {
        private val dateFormat = ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        }

        private fun formatDate(millis: Long): String {
            if (millis <= 0L) return ""
            return dateFormat.get()?.format(Date(millis)) ?: ""
        }
    }
}

/** 目录用文件夹图标，文件按类型区分。 */
private fun iconFor(item: FileItem): Int = when {
    item.path == null -> R.drawable.ic_parent_dir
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
