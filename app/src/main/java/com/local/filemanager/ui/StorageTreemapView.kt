package com.local.filemanager.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.local.filemanager.R
import java.util.Locale

/**
 * 存储占用树状图：按条目大小二分切分矩形区域。
 * 列表聚焦某项时高亮对应方块。
 */
class StorageTreemapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private class Block(val rect: RectF, val index: Int)

    private var entries: List<UsageEntry> = emptyList()
    private var colors: IntArray = IntArray(0)
    private var focusedIndex = -1
    private val blocks = ArrayList<Block>()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val corner = dp(8f)
    private val gap = dp(3f)

    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.fm_text)
        textSize = sp(12.5f)
        isFakeBoldText = true
    }
    private val sizePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.fm_text_secondary)
        textSize = sp(10.5f)
    }

    fun setData(entries: List<UsageEntry>, colors: IntArray) {
        this.entries = entries
        this.colors = colors
        focusedIndex = -1
        rebuild()
        invalidate()
    }

    fun setFocused(index: Int) {
        if (focusedIndex == index) return
        focusedIndex = index
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuild()
    }

    private fun rebuild() {
        blocks.clear()
        if (entries.isEmpty() || width <= 0 || height <= 0) return
        val area = RectF(
            paddingLeft.toFloat(),
            paddingTop.toFloat(),
            (width - paddingRight).toFloat(),
            (height - paddingBottom).toFloat()
        )
        if (area.width() <= 0f || area.height() <= 0f) return
        layoutGroup(entries.mapIndexed { index, entry -> index to entry.size }, area)
    }

    private fun layoutGroup(items: List<Pair<Int, Long>>, area: RectF) {
        if (items.isEmpty() || area.width() <= 0f || area.height() <= 0f) return
        if (items.size == 1) {
            blocks.add(Block(RectF(area), items[0].first))
            return
        }

        val total = items.sumOf { it.second }.coerceAtLeast(1L)
        var accumulated = 0L
        var split = 1
        for (i in 0 until items.size - 1) {
            accumulated += items[i].second
            if (accumulated * 2 >= total) {
                split = i + 1
                break
            }
        }

        val first = items.subList(0, split)
        val second = items.subList(split, items.size)
        val ratio = first.sumOf { it.second }.toDouble() / total

        if (area.width() >= area.height()) {
            val w = (area.width() * ratio).toFloat()
            layoutGroup(first, RectF(area.left, area.top, area.left + w, area.bottom))
            layoutGroup(second, RectF(area.left + w, area.top, area.right, area.bottom))
        } else {
            val h = (area.height() * ratio).toFloat()
            layoutGroup(first, RectF(area.left, area.top, area.right, area.top + h))
            layoutGroup(second, RectF(area.left, area.top + h, area.right, area.bottom))
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (block in blocks) {
            val rect = RectF(block.rect)
            rect.inset(gap / 2f, gap / 2f)
            if (rect.width() <= 1f || rect.height() <= 1f) continue

            val baseColor = if (colors.isEmpty()) {
                context.getColor(R.color.fm_seg_1)
            } else {
                colors[block.index % colors.size]
            }
            fillPaint.color = softFill(baseColor)
            canvas.drawRoundRect(rect, corner, corner, fillPaint)

            if (block.index == focusedIndex) {
                strokePaint.color = 0xFFFFFFFF.toInt()
                strokePaint.strokeWidth = dp(2f)
                val inner = RectF(rect)
                inner.inset(dp(1.5f), dp(1.5f))
                canvas.drawRoundRect(inner, corner, corner, strokePaint)

                strokePaint.color = context.getColor(R.color.fm_accent)
                strokePaint.strokeWidth = dp(3f)
                val outer = RectF(rect)
                outer.inset(dp(2.5f), dp(2.5f))
                canvas.drawRoundRect(outer, corner, corner, strokePaint)
            }

            drawLabel(canvas, rect, entries[block.index])
        }
    }

    private fun drawLabel(canvas: Canvas, rect: RectF, entry: UsageEntry) {
        val padding = dp(7f)
        val availableW = rect.width() - padding * 2
        val availableH = rect.height() - padding * 2
        if (availableW < dp(44f) || availableH < dp(26f)) return

        val name = TextUtils.ellipsize(
            entry.name,
            namePaint,
            availableW,
            TextUtils.TruncateAt.END
        ).toString()
        val nameY = rect.top + padding + namePaint.textSize
        canvas.drawText(name, rect.left + padding, nameY, namePaint)

        if (availableH >= dp(44f)) {
            val sizeY = nameY + sizePaint.textSize + dp(3f)
            if (sizeY < rect.bottom - padding / 2f) {
                canvas.drawText(formatSize(entry.size), rect.left + padding, sizeY, sizePaint)
            }
        }
    }

    /** 把高饱和分段色和白色混合，得到浅色卡片底色。 */
    private fun softFill(color: Int): Int {
        val ratio = 0.30f
        return Color.rgb(
            (Color.red(color) * ratio + 255 * (1f - ratio)).toInt(),
            (Color.green(color) * ratio + 255 * (1f - ratio)).toInt(),
            (Color.blue(color) * ratio + 255 * (1f - ratio)).toInt()
        )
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
        return String.format(Locale.US, "%.2f %s", value, units[index])
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun sp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        value,
        resources.displayMetrics
    )
}
