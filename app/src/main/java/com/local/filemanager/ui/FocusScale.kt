package com.local.filemanager.ui

import android.view.View
import android.view.animation.DecelerateInterpolator

/** 焦点微缩放的统一实现：卡片、顶栏操作按钮与存储标签共用。 */
internal object FocusScale {

    fun apply(
        view: View,
        focusedScale: Float,
        focusedZ: Float = 8f,
        onFocusChange: ((Boolean) -> Unit)? = null
    ) {
        view.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) focusedScale else 1f
            v.animate()
                .scaleX(scale)
                .scaleY(scale)
                .translationZ(if (hasFocus) focusedZ else 0f)
                .setDuration(120)
                .setInterpolator(DecelerateInterpolator())
                .start()
            onFocusChange?.invoke(hasFocus)
        }
    }
}
