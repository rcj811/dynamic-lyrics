package com.rcj.dynamiclyrics

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AppSettings(
    val overlay: Boolean = true,
    val overlayLocked: Boolean = false,
    val overlayFont: Int = 20,
    val overlayLines: Int = 2,         // 1 = 只顯示目前句，2 = 加翻譯
    val notification: Boolean = true,  // 鎖定畫面 / 通知列歌詞
    val wakeShow: Boolean = false,     // 點亮螢幕直接顯示全螢幕歌詞
    val translation: Boolean = true,
    val lyricFont: Int = 26,           // 全螢幕歌詞字體
    val autoUpdate: Boolean = true,    // 線上自動更新
)

object Prefs {
    private lateinit var sp: SharedPreferences
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings

    fun init(context: Context) {
        sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        _settings.value = read()
    }

    private fun read() = AppSettings(
        overlay = sp.getBoolean("overlay", true),
        overlayLocked = sp.getBoolean("overlayLocked", false),
        overlayFont = sp.getInt("overlayFont", 20),
        overlayLines = sp.getInt("overlayLines", 2),
        notification = sp.getBoolean("notification", true),
        wakeShow = sp.getBoolean("wakeShow", false),
        translation = sp.getBoolean("translation", true),
        lyricFont = sp.getInt("lyricFont", 26),
        autoUpdate = sp.getBoolean("autoUpdate", true),
    )

    fun update(f: (AppSettings) -> AppSettings) {
        val n = f(_settings.value)
        _settings.value = n
        sp.edit()
            .putBoolean("overlay", n.overlay)
            .putBoolean("overlayLocked", n.overlayLocked)
            .putInt("overlayFont", n.overlayFont)
            .putInt("overlayLines", n.overlayLines)
            .putBoolean("notification", n.notification)
            .putBoolean("wakeShow", n.wakeShow)
            .putBoolean("translation", n.translation)
            .putInt("lyricFont", n.lyricFont)
            .putBoolean("autoUpdate", n.autoUpdate)
            .apply()
    }

    // 懸浮窗位置
    var overlayY: Int
        get() = sp.getInt("overlayY", 300)
        set(v) = sp.edit().putInt("overlayY", v).apply()

    // 每首歌的時間微調（毫秒，正數 = 歌詞提早出現）
    fun offset(key: String): Long = sp.getLong("off:$key", 0)
    fun setOffset(key: String, v: Long) = sp.edit().putLong("off:$key", v).apply()

    fun str(name: String): String = sp.getString(name, "") ?: ""
    fun setStr(name: String, v: String?) = sp.edit().putString(name, v).apply()
    fun long(name: String): Long = sp.getLong(name, 0)
    fun setLong(name: String, v: Long) = sp.edit().putLong(name, v).apply()
}
