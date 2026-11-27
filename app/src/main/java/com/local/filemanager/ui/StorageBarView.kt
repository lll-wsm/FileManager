package com.local.filemanager.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.local.filemanager.R

/**
 * 侧边栏底部的占用条：
 * 有分布数据时按条目分色，没有数据时显示单色已用/总量。
 */
class StorageBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class Segment(val size: Long, val color: Int)

    private var used = 0L
    private var total = 0L
    private var segments: List<Segment> = emptyList()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val trackColor = context.getColor(R.color.fm_line)
    private val accent = context.getColor(R.color.fm_accent)

    fun setUsage(used: Long, total: Long, segments: List<Segment> = emptyList()) {
        this.used = used
        this.total = total
        this.segments = segments
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        rect.set(0f, 0f, w, h)
        path.reset()
        path.addRoundRect(rect, h / 2f, h / 2f, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)

        paint.color = trackColor
        canvas.drawRect(rect, paint)

        if (total > 0L) {
            if (segments.isEmpty()) {
                val fraction = (used.toDouble() / total).coerceIn(0.0, 1.0)
                paint.color = accent
                canvas.drawRect(0f, 0f, (w * fraction).toFloat(), h, paint)
            } else {
                // 有分布数据时按分析内容归一化，铺满占用条
                val sum = segments.sumOf { it.size }.coerceAtLeast(1L)
                var x = 0f
                for (segment in segments) {
                    val segWidth = (w * segment.size.toDouble() / sum).toFloat()
                    if (segWidth <= 0f) continue
                    paint.color = segment.color
                    canvas.drawRect(x, 0f, x + segWidth, h, paint)
                    x += segWidth
                }
            }
        }
        canvas.restore()
    }
}
