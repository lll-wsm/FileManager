package com.local.filemanager.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.local.filemanager.R

/**
 * 自绘浅色对话框。
 *
 * 部分电视固件会把系统 Material 对话框主题强制成深色（即使显式指定 Light 主题），
 * 与 macOS 风格界面冲突；这里统一用应用内的浅色卡片布局。
 */
object LightDialogs {

    fun showText(
        context: Context,
        title: String,
        initial: String,
        hint: String,
        onConfirm: (String) -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_text_input, null)
        val input = view.findViewById<EditText>(R.id.dialog_input)
        view.findViewById<TextView>(R.id.dialog_title).text = title
        input.setText(initial)
        input.setSelection(initial.length)
        if (hint.isNotEmpty()) input.hint = hint

        val dialog = build(context, view, 420)
        val confirm = view.findViewById<TextView>(R.id.dialog_confirm)
        view.findViewById<TextView>(R.id.dialog_cancel).setOnClickListener { dialog.dismiss() }
        confirm.setOnClickListener {
            onConfirm(input.text.toString().trim())
            dialog.dismiss()
        }
        // EditText 会吞掉方向键，单独把「下」交给按钮，保证遥控器能离开输入框
        input.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                confirm.requestFocus()
                true
            } else {
                false
            }
        }
        dialog.show()
        input.requestFocus()
    }

    fun showConfirm(context: Context, title: String, message: String, onConfirm: () -> Unit) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_confirm, null)
        view.findViewById<TextView>(R.id.dialog_title).text = title
        view.findViewById<TextView>(R.id.dialog_message).text = message

        val dialog = build(context, view, 420)
        val cancel = view.findViewById<TextView>(R.id.dialog_cancel)
        cancel.setOnClickListener { dialog.dismiss() }
        view.findViewById<TextView>(R.id.dialog_confirm).setOnClickListener {
            onConfirm()
            dialog.dismiss()
        }
        dialog.show()
        cancel.requestFocus()
    }

    fun showMenu(context: Context, title: String, items: List<String>, onPick: (Int) -> Unit) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_list_menu, null)
        view.findViewById<TextView>(R.id.dialog_title).text = title
        val container = view.findViewById<LinearLayout>(R.id.dialog_items)

        val dialog = build(context, view, 380)
        var first: View? = null
        items.forEachIndexed { index, label ->
            val item = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(context.getColor(R.color.fm_text))
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(context, 10), 0, dp(context, 10), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(context, 42)
                )
                setBackgroundResource(R.drawable.bg_fm_dialog_item)
                isFocusable = true
                isClickable = true
                setOnClickListener {
                    onPick(index)
                    dialog.dismiss()
                }
            }
            FocusScale.apply(item, 1.02f)
            container.addView(item)
            if (first == null) first = item
        }
        dialog.show()
        first?.requestFocus()
    }

    private fun build(context: Context, content: View, widthDp: Int): Dialog {
        val dialog = Dialog(context)
        dialog.setContentView(content)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.32f)
            setLayout(dp(context, widthDp), WindowManager.LayoutParams.WRAP_CONTENT)
        }
        dialog.setCanceledOnTouchOutside(true)
        return dialog
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
