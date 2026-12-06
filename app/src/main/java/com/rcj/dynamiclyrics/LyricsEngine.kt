package com.rcj.dynamiclyrics

import android.content.Context
import android.util.Log
import com.rcj.dynamiclyrics.lyrics.LyricLine
import com.rcj.dynamiclyrics.lyrics.Lyrics
import com.rcj.dynamiclyrics.lyrics.LyricsFinder
import com.rcj.dynamiclyrics.lyrics.TextUtil
import com.rcj.dynamiclyrics.lyrics.ZhConverter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

sealed interface LyricsState {
    data object Idle : LyricsState
    data class Loading(val track: Track) : LyricsState
    data class Found(val track: Track, val lyrics: Lyrics) : LyricsState
    data class NotFound(val track: Track, val reason: String = "找不到歌詞") : LyricsState
}

/** 換歌時自動找歌詞；結果存在手機裡，下次秒開。 */
object LyricsEngine {
    const val TAG = "DL"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow<LyricsState>(LyricsState.Idle)
    val state: StateFlow<LyricsState> = _state
    private lateinit var app: Context
    private var job: Job? = null

    val zh: ZhConverter by lazy { app.assets.open("s2tw.txt").use { ZhConverter.load(it) } }

    val finder: LyricsFinder by lazy { LyricsFinder(zh = zh, log = { Log.i(TAG, it) }) }

    fun init(context: Context) {
        app = context.applicationContext
        scope.launch {
            NowPlaying.state.map { it.track }.distinctUntilChanged { a, b -> a?.key == b?.key }.collect { t ->
                if (t == null) {
                    job?.cancel(); _state.value = LyricsState.Idle
                } else load(t)
            }
        }
    }

    /** 歌曲長度晚一點才知道時（YouTube 剛開始播），補上不重新搜尋。 */
    private fun load(t: Track, force: Boolean = false) {
        job?.cancel()
        _state.value = LyricsState.Loading(t)
        job = scope.launch {
            val cached = if (force) null else withContext(Dispatchers.IO) { readCache(t) }
            if (cached != null) {
                _state.value = LyricsState.Found(t, cached)
                return@launch
            }
            // 等一下長度資訊（最多 1.5 秒），比對比較準
            var track = t
            if (track.durationMs <= 0) {
                kotlinx.coroutines.delay(1500)
                NowPlaying.state.value.track?.takeIf { it.key == t.key }?.let { track = it }
            }
            val res = withContext(Dispatchers.IO) {
                try {
                    finder.find(track.title, track.artist, track.durationMs)
                } catch (e: Exception) {
                    Log.w(TAG, "找歌詞失敗", e)
                    null
                }
            }
            if (res != null) {
                withContext(Dispatchers.IO) { writeCache(t, res) }
                Log.i(TAG, "歌詞來源 ${res.source}，${res.lines.size} 行，同步=${res.synced}，翻譯=${res.translationSource}")
                _state.value = LyricsState.Found(t, res)
            } else {
                _state.value = LyricsState.NotFound(t)
            }
        }
    }

    fun reload() {
        NowPlaying.state.value.track?.let { load(it, force = true) }
    }

    /** 手動換歌詞：搜尋所有來源，並抓好每一個的歌詞內容給使用者預覽。 */
    suspend fun previews(title: String, artist: String, durationMs: Long): List<LyricsFinder.Preview> =
        withContext(Dispatchers.IO) {
            try { finder.previewAll(title, artist, durationMs).filter { it.lyrics != null } } catch (e: Exception) { Log.w(TAG, "列出歌詞來源失敗", e); emptyList() }
        }

    /** 使用者選定某一份歌詞（會補翻譯、轉繁體，並記住這首歌的選擇）。 */
    suspend fun choose(t: Track, p: LyricsFinder.Preview, all: List<LyricsFinder.Preview>): Boolean {
        val raw = p.lyrics ?: return false
        val l = withContext(Dispatchers.IO) {
            try { finder.finish(raw, all.filter { it !== p }.mapNotNull { it.lyrics }) } catch (_: Exception) { null }
        } ?: return false
        withContext(Dispatchers.IO) { writeCache(t, l) }
        Log.i(TAG, "手動選擇歌詞：${p.s.c.source}「${p.s.c.title}」翻譯=${l.translationSource}")
        if (NowPlaying.state.value.track?.key == t.key) _state.value = LyricsState.Found(t, l)
        return true
    }

    /** 目前播放位置（含微調）。 */
    fun positionFor(ps: PlayState): Long {
        val t = ps.track ?: return 0
        return ps.positionNow() + Prefs.offset(t.key)
    }

    // ---------------- 快取 ----------------

    private fun file(t: Track): File {
        val md = MessageDigest.getInstance("MD5").digest(t.key.toByteArray())
        val name = md.joinToString("") { "%02x".format(it) }
        return File(File(app.filesDir, "lyrics").apply { mkdirs() }, "$name.json")
    }

    private fun readCache(t: Track): Lyrics? = try {
        val f = file(t)
        if (!f.exists()) null else {
            val o = JSONObject(f.readText())
            val arr = o.getJSONArray("lines")
            Lyrics(
                List(arr.length()) { i ->
                    val l = arr.getJSONObject(i)
                    LyricLine(l.getLong("t"), l.getString("s"), l.optString("tr").takeIf { it.isNotEmpty() })
                },
                o.getBoolean("synced"), o.getString("src"), o.optString("tsrc").takeIf { it.isNotEmpty() },
            )
        }
    } catch (_: Exception) {
        null
    }

    private fun writeCache(t: Track, l: Lyrics) {
        try {
            val arr = JSONArray()
            l.lines.forEach { arr.put(JSONObject().put("t", it.timeMs).put("s", it.text).put("tr", it.translation ?: "")) }
            file(t).writeText(
                JSONObject().put("lines", arr).put("synced", l.synced).put("src", l.source)
                    .put("tsrc", l.translationSource ?: "").put("title", t.title).put("artist", t.artist).toString()
            )
        } catch (_: Exception) {
        }
    }

    fun isForeign(l: Lyrics) = TextUtil.needsTranslation(l)
}
