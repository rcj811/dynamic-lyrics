package com.rcj.dynamiclyrics

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.rcj.dynamiclyrics.lyrics.LyricLine
import com.rcj.dynamiclyrics.lyrics.Lrc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 目前要顯示的歌詞內容（給懸浮窗、通知、小工具、畫面共用）。 */
data class LineInfo(
    val track: Track?,
    val index: Int,
    val current: String,
    val translation: String?,
    val next: String,
    val progress: Float,
    val playing: Boolean,
    val status: String,
)

/**
 * 歌詞輸出中心：每 0.1 秒更新懸浮窗掃色；換句時更新鎖定畫面通知與桌面小工具。
 * 由 App 啟動，常駐在 App 行程（MediaListener / PlaybackService 讓行程保持存活）。
 */
object Displays {
    const val CHANNEL = "lyrics"
    private const val NOTIF_ID = 7
    private var started = false
    private lateinit var app: Context
    private var overlay: LyricsOverlay? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** 主畫面正在顯示歌詞時，不需要懸浮窗 */
    @Volatile var appVisible = false

    private var lastKey = ""
    private var lastPlayingAt = 0L
    private var notifShown = false

    fun ensureStarted(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        createChannel()
        registerScreenOn()
        scope.launch {
            while (true) {
                try { tick() } catch (_: Exception) {}
                delay(100)
            }
        }
        scope.launch { Prefs.settings.collect { s -> overlay?.apply(s); lastKey = "" } }
    }

    fun info(): LineInfo {
        val ps = NowPlaying.state.value
        val st = LyricsEngine.state.value
        val t = ps.track
        val status = when (st) {
            is LyricsState.Loading -> "正在尋找歌詞…"
            is LyricsState.NotFound -> "找不到歌詞"
            is LyricsState.Idle -> ""
            is LyricsState.Found -> ""
        }
        val found = st as? LyricsState.Found
        if (t == null || found == null || found.track.key != t.key || found.lyrics.lines.isEmpty()) {
            return LineInfo(t, -1, t?.title ?: "", t?.artist, "", 0f, ps.playing, status)
        }
        val lines: List<LyricLine> = found.lyrics.lines
        if (!found.lyrics.synced) {
            return LineInfo(t, -1, t.title, t.artist, "", 0f, ps.playing, "（此歌詞沒有時間軸）")
        }
        val pos = LyricsEngine.positionFor(ps)
        val i = Lrc.indexAt(lines, pos)
        if (i < 0) return LineInfo(t, -1, t.title, t.artist, lines.firstOrNull()?.text ?: "", 0f, ps.playing, "")
        val l = lines[i]
        val cur = l.text.ifBlank { "♪" }
        return LineInfo(t, i, cur, l.translation, lines.getOrNull(i + 1)?.text ?: "", Lrc.progress(lines, i, pos, t.durationMs), ps.playing, "")
    }

    private fun tick() {
        val s = Prefs.settings.value
        val li = info()
        val now = SystemClock.elapsedRealtime()
        if (li.playing) lastPlayingAt = now
        val active = li.track != null && (li.playing || now - lastPlayingAt < 8000)

        // ---- 懸浮窗 ----
        val wantOverlay = s.overlay && active && !appVisible
        if (wantOverlay) {
            val o = overlay ?: LyricsOverlay(app).also { it.apply(s); overlay = it }
            if (!o.isShown) o.show()
            val sub = if (li.index < 0 && li.status.isNotEmpty()) li.status else li.translation
            o.setLines(li.current, sub, li.progress, li.index < 0 || (s.translation && s.overlayLines >= 2), li.playing)
        } else overlay?.hide()

        // ---- 換句才更新的 ----
        val key = "${li.track?.key}|${li.index}|${li.playing}|${li.status}|$active"
        if (key == lastKey) return
        lastKey = key
        updateNotification(li, s, active)
        updateWidgets(li)
    }

    // ---------------- 鎖定畫面 / 通知列 ----------------

    private fun createChannel() {
        val nm = app.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "歌詞", NotificationManager.IMPORTANCE_LOW).apply {
                description = "在通知列與鎖定畫面顯示目前歌詞"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
        }
    }

    private fun canNotify() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun pi(action: String, code: Int) = PendingIntent.getBroadcast(
        app, code, Intent(app, ActionReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openApp() = PendingIntent.getActivity(
        app, 1, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun updateNotification(li: LineInfo, s: AppSettings, active: Boolean) {
        val nm = app.getSystemService(NotificationManager::class.java)
        if (!s.notification || !active || !canNotify()) {
            if (notifShown) { nm.cancel(NOTIF_ID); notifShown = false }
            return
        }
        val t = li.track ?: return
        val title = li.current.ifBlank { t.title }
        val sub = listOfNotNull(
            li.translation?.takeIf { s.translation && it.isNotBlank() },
            if (li.index >= 0) "${t.title} · ${t.artist}".trim(' ', '·') else li.status.ifBlank { t.artist },
        ).joinToString("\n")
        val b = Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_music)
            .setContentTitle(title)
            .setContentText(sub.lineSequence().firstOrNull() ?: "")
            .setStyle(Notification.BigTextStyle().bigText(sub))
            .setOnlyAlertOnce(true)
            .setOngoing(li.playing)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(openApp())
            .addAction(Notification.Action.Builder(null, "上一首", pi(ActionReceiver.PREV, 11)).build())
            .addAction(Notification.Action.Builder(null, if (li.playing) "暫停" else "播放", pi(ActionReceiver.TOGGLE, 12)).build())
            .addAction(Notification.Action.Builder(null, "下一首", pi(ActionReceiver.NEXT, 13)).build())
        if (s.overlay && s.overlayLocked) b.addAction(Notification.Action.Builder(null, "解鎖懸浮窗", pi(ActionReceiver.UNLOCK, 14)).build())
        try {
            nm.notify(NOTIF_ID, b.build())
            notifShown = true
        } catch (_: SecurityException) {
        }
    }

    // ---------------- 桌面小工具 ----------------

    fun updateWidgets(li: LineInfo = info()) {
        val mgr = AppWidgetManager.getInstance(app)
        val cn = ComponentName(app, LyricsWidget::class.java)
        val ids = try { mgr.getAppWidgetIds(cn) } catch (_: Exception) { IntArray(0) }
        if (ids.isEmpty()) return
        val v = RemoteViews(app.packageName, R.layout.widget_lyrics)
        val t = li.track
        v.setTextViewText(R.id.w_title, if (t == null) "靈動歌詞" else "${t.title} · ${t.artist}".trim(' ', '·'))
        v.setTextViewText(R.id.w_line, when {
            t == null -> "播放音樂時顯示歌詞"
            li.index >= 0 -> li.current
            li.status.isNotEmpty() -> li.status
            else -> "♪"
        })
        val tr = if (Prefs.settings.value.translation) li.translation.orEmpty() else ""
        v.setTextViewText(R.id.w_trans, if (li.index >= 0) tr else "")
        v.setTextViewText(R.id.w_next, li.next)
        v.setImageViewResource(R.id.w_play, if (li.playing) R.drawable.ic_pause else R.drawable.ic_play)
        v.setOnClickPendingIntent(R.id.w_root, openApp())
        v.setOnClickPendingIntent(R.id.w_prev, pi(ActionReceiver.PREV, 21))
        v.setOnClickPendingIntent(R.id.w_play, pi(ActionReceiver.TOGGLE, 22))
        v.setOnClickPendingIntent(R.id.w_next_btn, pi(ActionReceiver.NEXT, 23))
        try { mgr.updateAppWidget(cn, v) } catch (_: Exception) {}
    }

    // ---------------- 點亮螢幕顯示歌詞 ----------------

    private fun registerScreenOn() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val s = Prefs.settings.value
                if (!s.wakeShow || !NowPlaying.state.value.playing) return
                if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(app)) return
                try {
                    app.startActivity(
                        Intent(app, MainActivity::class.java)
                            .putExtra(MainActivity.EXTRA_LOCK, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                } catch (_: Exception) {}
            }
        }
        ContextCompat.registerReceiver(app, r, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED)
    }
}

/** 通知 / 小工具按鈕。 */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val PREV = "com.rcj.dynamiclyrics.PREV"
        const val NEXT = "com.rcj.dynamiclyrics.NEXT"
        const val TOGGLE = "com.rcj.dynamiclyrics.TOGGLE"
        const val UNLOCK = "com.rcj.dynamiclyrics.UNLOCK"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val t = NowPlaying.transport()
        when (intent.action) {
            PREV -> t?.prev()
            NEXT -> t?.next()
            TOGGLE -> t?.playPause()
            UNLOCK -> Prefs.update { it.copy(overlayLocked = false) }
        }
    }
}
