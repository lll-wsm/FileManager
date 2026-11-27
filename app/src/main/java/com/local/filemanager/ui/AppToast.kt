package com.local.filemanager.ui

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.local.filemanager.R

/**
 * 应用内浅色提示条。
 *
 * 系统 Toast 在这台电视上是深色胶囊 + 应用图标，和浅色界面不统一；
 * 这里用窗口内叠加的浅色胶囊代替，且不可聚焦，不影响遥控器寻路。
 */
object AppToast {

    private val handler = Handler(Looper.getMainLooper())
    private var current: View? = null
    private var pendingDismiss: Runnable? = null

    fun show(activity: Activity, text: CharSequence, long: Boolean = false) {
        if (activity.isFinishing) return
        val root = activity.findViewById<ViewGroup>(R.id.container)
            ?: activity.findViewById(android.R.id.content)
            ?: return

        pendingDismiss?.let { handler.removeCallbacks(it) }
        current?.let { (it.parent as? ViewGroup)?.removeView(it) }
        pendingDismiss = null
        current = null

        val view = TextView(activity).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(activity.getColor(R.color.fm_text))
            setBackgroundResource(R.drawable.bg_fm_toast)
            setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), dp(activity, 10))
            elevation = dp(activity, 8).toFloat()
            isFocusable = false
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            alpha = 0f
            translationY = dp(activity, 8).toFloat()
        }

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(activity, 110) }
        root.addView(view, params)
        view.bringToFront()
        current = view

        view.animate().alpha(1f).translationY(0f).setDuration(160).start()

        val dismiss = Runnable {
            view.animate()
                .alpha(0f)
                .translationY(dp(activity, 6).toFloat())
                .setDuration(160)
                .withEndAction {
                    (view.parent as? ViewGroup)?.removeView(view)
                    if (current === view) current = null
                }
                .start()
        }
        pendingDismiss = dismiss
        handler.postDelayed(dismiss, if (long) 3400 else 2400)
    }

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
