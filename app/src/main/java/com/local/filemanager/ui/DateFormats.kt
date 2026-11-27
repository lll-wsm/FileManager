package com.local.filemanager.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 日期格式化。SimpleDateFormat 非线程安全，各线程独立持有一份。 */
internal object DateFormats {

    private val fullFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    }
    private val dayFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    }

    /** 列表日期列：2026-11-03 18:23 */
    fun formatFull(millis: Long): String =
        if (millis <= 0L) "" else fullFormat.get()?.format(Date(millis)) ?: ""

    /** 网格卡片上文件夹的副标题：2026-11-03 */
    fun formatDay(millis: Long): String =
        if (millis <= 0L) "" else dayFormat.get()?.format(Date(millis)) ?: ""
}
