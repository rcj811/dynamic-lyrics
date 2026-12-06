package com.rcj.dynamiclyrics

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Track(
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0,
    val pkg: String = "",
    val artUri: String? = null,
) {
    /** 用來判斷「換歌了」以及當快取檔名 */
    val key get() = "${title.trim().lowercase()}|${artist.trim().lowercase()}"
}

/** 播放控制（Spotify / 其他 App 用 MediaController，自己的播放器直接控制 ExoPlayer）。 */
interface Transport {
    fun playPause()
    fun next()
    fun prev()
    fun seekTo(ms: Long)
}

data class PlayState(
    val track: Track? = null,
    val playing: Boolean = false,
    val posMs: Long = 0,
    val at: Long = SystemClock.elapsedRealtime(),
    val speed: Float = 1f,
    val source: String = "", // 套件名稱，自己的播放器 = 本 App
) {
    fun positionNow(now: Long = SystemClock.elapsedRealtime()): Long =
        if (playing) posMs + ((now - at) * speed).toLong() else posMs
}

/**
 * 「現在在播什麼」的唯一來源。
 * 自己的 YouTube 播放器與其他 App（Spotify 等）都會回報；正在播放的優先。
 */
object NowPlaying {
    private val states = HashMap<String, PlayState>()
    private val transports = HashMap<String, Transport>()
    private val _state = MutableStateFlow(PlayState())
    val state: StateFlow<PlayState> = _state.asStateFlow()

    /** 目前顯示的來源（套件名稱） */
    @Volatile var activeSource: String = ""
        private set

    @Synchronized
    fun report(source: String, s: PlayState?, transport: Transport? = null) {
        if (s == null || s.track == null) {
            states.remove(source)
            transports.remove(source)
        } else {
            states[source] = s.copy(source = source)
            if (transport != null) transports[source] = transport
        }
        recompute()
    }

    @Synchronized
    private fun recompute() {
        val cur = states[activeSource]
        val pick = when {
            cur != null && cur.playing -> cur
            else -> states.values.filter { it.playing }.maxByOrNull { it.at }
                ?: cur
                ?: states.values.maxByOrNull { it.at }
        }
        activeSource = pick?.source ?: ""
        _state.value = pick ?: PlayState()
    }

    fun transport(): Transport? = synchronized(this) { transports[activeSource] }
}
