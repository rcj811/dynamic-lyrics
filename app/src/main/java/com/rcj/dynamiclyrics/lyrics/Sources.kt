package com.rcj.dynamiclyrics.lyrics

import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object Http {
    const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val b = Request.Builder().url(url).header("User-Agent", UA)
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            return r.body?.string() ?: ""
        }
    }

    fun postForm(url: String, form: Map<String, String>, headers: Map<String, String> = emptyMap()): String {
        val fb = FormBody.Builder()
        form.forEach { (k, v) -> fb.add(k, v) }
        val b = Request.Builder().url(url).post(fb.build()).header("User-Agent", UA)
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            return r.body?.string() ?: ""
        }
    }
}

/** 搜尋到的候選歌曲（還沒抓歌詞）。 */
data class Candidate(
    val source: String,
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    /** LRCLIB 搜尋結果直接帶歌詞，省一次請求 */
    val inlineSynced: String? = null,
    val inlinePlain: String? = null,
)

interface LyricSource {
    val name: String
    fun search(title: String, artist: String, durationMs: Long): List<Candidate>
    fun fetch(c: Candidate): Lyrics?
}

// ---------------------------------------------------------------- 網易雲

object NetEase : LyricSource {
    override val name = "網易雲"
    private val headers = mapOf("Referer" to "https://music.163.com/", "Cookie" to "os=pc; appver=2.9.7")

    override fun search(title: String, artist: String, durationMs: Long): List<Candidate> {
        val body = Http.postForm(
            "https://music.163.com/api/search/get/web",
            mapOf("s" to "$title $artist".trim(), "type" to "1", "limit" to "10", "offset" to "0"),
            headers,
        )
        return parseSearch(body)
    }

    fun parseSearch(body: String): List<Candidate> {
        val songs = JSONObject(body).optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
        return (0 until songs.length()).map { i ->
            val s = songs.getJSONObject(i)
            val artists = s.optJSONArray("artists") ?: s.optJSONArray("ar") ?: JSONArray()
            Candidate(
                name, s.get("id").toString(), s.optString("name"),
                (0 until artists.length()).joinToString(" ") { artists.getJSONObject(it).optString("name") },
                s.optLong("duration", s.optLong("dt", 0)),
            )
        }
    }

    override fun fetch(c: Candidate): Lyrics? {
        val body = Http.get("https://music.163.com/api/song/lyric?id=${c.id}&lv=1&kv=1&tv=-1", headers)
        return parseLyric(body)
    }

    fun parseLyric(body: String): Lyrics? {
        val j = JSONObject(body)
        if (j.optBoolean("nolyric") || j.optBoolean("uncollected")) return null
        val lrc = j.optJSONObject("lrc")?.optString("lyric")
        val t = j.optJSONObject("tlyric")?.optString("lyric")
        return Lrc.build(lrc, t, name)
    }
}

// ---------------------------------------------------------------- QQ 音樂

object QQMusic : LyricSource {
    override val name = "QQ音樂"
    private val headers = mapOf("Referer" to "https://y.qq.com/")

    override fun search(title: String, artist: String, durationMs: Long): List<Candidate> {
        val url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp".toHttpUrl().newBuilder()
            .addQueryParameter("w", "$title $artist".trim())
            .addQueryParameter("format", "json")
            .addQueryParameter("p", "1")
            .addQueryParameter("n", "10")
            .addQueryParameter("cr", "1")
            .build().toString()
        return parseSearch(Http.get(url, headers))
    }

    fun parseSearch(body: String): List<Candidate> {
        val json = body.trim().let { if (it.startsWith("callback(")) it.removePrefix("callback(").removeSuffix(")") else it }
        val list = JSONObject(json).optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val s = list.getJSONObject(i)
            val mid = s.optString("songmid").ifEmpty { return@mapNotNull null }
            val singers = s.optJSONArray("singer") ?: JSONArray()
            Candidate(
                name, mid, s.optString("songname"),
                (0 until singers.length()).joinToString(" ") { singers.getJSONObject(it).optString("name") },
                s.optLong("interval", 0) * 1000,
            )
        }
    }

    override fun fetch(c: Candidate): Lyrics? {
        val body = Http.get(
            "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=${c.id}&format=json&nobase64=1&g_tk=5381",
            headers,
        )
        return parseLyric(body)
    }

    fun parseLyric(body: String): Lyrics? {
        val json = body.trim().let { b ->
            val s = b.indexOf('{')
            val e = b.lastIndexOf('}')
            if (s >= 0 && e > s) b.substring(s, e + 1) else b
        }
        val j = JSONObject(json)
        val lrc = unescape(j.optString("lyric"))
        val trans = unescape(j.optString("trans"))
        return Lrc.build(lrc, trans, name)
    }

    /** QQ 音樂歌詞是 HTML 實體編碼（&#58; &#10; …）。 */
    fun unescape(s: String): String {
        if (s.isEmpty()) return s
        var t = Regex("""&#(\d+);""").replace(s) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
        t = Regex("""&#x([0-9a-fA-F]+);""").replace(t) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value }
        return t.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    }
}

// ---------------------------------------------------------------- LRCLIB

object LrcLib : LyricSource {
    override val name = "LRCLIB"
    private val headers = mapOf("Lrclib-Client" to "DynamicLyrics (https://github.com/rcj811/dynamic-lyrics)")

    override fun search(title: String, artist: String, durationMs: Long): List<Candidate> {
        val b = "https://lrclib.net/api/search".toHttpUrl().newBuilder().addQueryParameter("track_name", title)
        if (artist.isNotBlank()) b.addQueryParameter("artist_name", artist)
        var list = parseSearch(Http.get(b.build().toString(), headers))
        if (list.isEmpty()) {
            val q = "https://lrclib.net/api/search".toHttpUrl().newBuilder().addQueryParameter("q", "$title $artist".trim())
            list = parseSearch(Http.get(q.build().toString(), headers))
        }
        return list
    }

    fun parseSearch(body: String): List<Candidate> {
        val arr = JSONArray(body)
        return (0 until minOf(arr.length(), 15)).map { i ->
            val o = arr.getJSONObject(i)
            Candidate(
                name, o.opt("id").toString(), o.optString("trackName"), o.optString("artistName"),
                (o.optDouble("duration", 0.0) * 1000).toLong(),
                inlineSynced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" },
                inlinePlain = o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" },
            )
        }
    }

    override fun fetch(c: Candidate): Lyrics? {
        if (c.inlineSynced != null || c.inlinePlain != null) return Lrc.build(c.inlineSynced ?: c.inlinePlain, null, name)
        val o = JSONObject(Http.get("https://lrclib.net/api/get/${c.id}", headers))
        val synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
        val plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
        return Lrc.build(synced ?: plain, null, name)
    }
}

// ---------------------------------------------------------------- Google 翻譯

object GoogleTranslate {
    /** 逐行翻譯成繁體中文；回傳與輸入同長度（失敗的行為 null）。 */
    fun translateLines(lines: List<String>): List<String?> {
        val out = MutableList<String?>(lines.size) { null }
        val idx = lines.indices.filter { lines[it].isNotBlank() }
        // 分批（每批約 3500 字）
        var start = 0
        while (start < idx.size) {
            var end = start
            var len = 0
            while (end < idx.size && len + lines[idx[end]].length < 3500) { len += lines[idx[end]].length + 1; end++ }
            if (end == start) end = start + 1
            val batch = idx.subList(start, end)
            val joined = batch.joinToString("\n") { lines[it].replace("\n", " ") }
            val res = translate(joined)
            val parts = res?.split("\n")
            if (parts != null && parts.size == batch.size) {
                batch.forEachIndexed { k, i -> out[i] = parts[k].trim().takeIf { it.isNotEmpty() } }
            } else {
                // 行數對不上：改成一行一行翻
                for (i in batch) out[i] = translate(lines[i])?.trim()
            }
            start = end
        }
        return out
    }

    fun translate(text: String): String? = try {
        val body = Http.postForm(
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=zh-TW&dt=t",
            mapOf("q" to text),
        )
        parse(body)
    } catch (_: Exception) {
        null
    }

    fun parse(body: String): String? {
        val segs = JSONArray(body).optJSONArray(0) ?: return null
        val sb = StringBuilder()
        for (i in 0 until segs.length()) {
            val s = segs.optJSONArray(i) ?: continue
            sb.append(s.optString(0))
        }
        return sb.toString()
    }
}
