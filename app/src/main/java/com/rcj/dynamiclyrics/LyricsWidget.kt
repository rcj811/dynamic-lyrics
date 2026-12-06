package com.rcj.dynamiclyrics

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context

/** 桌面歌詞小工具：內容由 Displays 在換句時更新。 */
class LyricsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Displays.ensureStarted(context)
        Displays.updateWidgets()
    }
}
