package com.rcj.dynamiclyrics.lyrics

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 找歌詞流程：
 * 1. 清理標題 → 同時查 網易雲 / QQ音樂 / LRCLIB
 * 2. 依「歌名、歌手、長度」打分，挑分數最高且有時間軸的
 * 3. 外文歌：先用現成中文翻譯（網易雲 / QQ 常有），沒有再用 Google 翻譯
 * 4. 簡體字一律轉台灣正體
 */
class LyricsFinder(
    private val sources: List<LyricSource> = listOf(NetEase, QQMusic, LrcLib),
    private val zh: ZhConverter? = null,
    private val translator: ((List<String>) -> List<String?>)? = { GoogleTranslate.translateLines(it) },
    private val log: (String) -> Unit = {},
) {
    data class Scored(val c: Candidate, val score: Double)

    private val conv: (String) -> String = { s -> zh?.toTw(s) ?: s }

    /** 搜尋所有來源，回傳依分數排序的候選（給「換歌詞」清單用）。 */
    fun searchAll(title: String, artist: String, durationMs: Long): List<Scored> {
        val pool = Executors.newFixedThreadPool(sources.size)
        try {
            val futures = sources.map { s ->
                pool.submit(Callable {
                    try {
                        s.search(title, artist, durationMs)
                    } catch (e: Exception) {
                        log("${s.name} 搜尋失敗：${e.message}")
                        emptyList()
                    }
                })
            }
            val all = futures.flatMap { f ->
                try { f.get(15, TimeUnit.SECONDS) } catch (_: Exception) { emptyList() }
            }
            return all.map { Scored(it, score(it, title, artist, durationMs, conv)) }.sortedByDescending { it.score }
        } finally {
            pool.shutdownNow()
        }
    }

    fun find(rawTitle: String, rawArtist: String, durationMs: Long): Lyrics? {
        val q = TextUtil.cleanQuery(rawTitle, rawArtist)
        log("搜尋歌詞：「${q.title}」/「${q.artist}」 長度 ${durationMs / 1000}s")
        // 「晴天 Sunny Day」「周杰倫 Jay Chou」：先用只有中日文的版本搜尋
        val cjkTitle = TextUtil.preferCjk(q.title)
        val cjkArtist = TextUtil.preferCjk(q.artist)
        val tries = linkedSetOf(cjkTitle to cjkArtist, q.title to q.artist, cjkTitle to "")
        var ranked = emptyList<Scored>()
        for ((t, a) in tries) {
            ranked = (ranked + searchAll(t, a, durationMs))
                .map { Scored(it.c, maxOf(score(it.c, q.title, q.artist, durationMs, conv), score(it.c, cjkTitle, cjkArtist, durationMs, conv))) }
                .distinctBy { it.c.source + "|" + it.c.id }
                .sortedByDescending { it.score }
            if (ranked.any { it.score >= ACCEPT + 0.2 }) break
        }
        ranked.take(6).forEach { log("  候選 ${"%.2f".format(it.score)} [${it.c.source}] ${it.c.title} - ${it.c.artist} (${it.c.durationMs / 1000}s)") }
        return pick(ranked)
    }

    /** 抓到歌詞的候選（給自動挑選與「換歌詞」清單用）。 */
    data class Preview(val s: Scored, val lyrics: Lyrics?) {
        val script get() = lyrics?.let { TextUtil.scriptLabel(it.plainText) } ?: ""
        val romanized get() = lyrics?.let { TextUtil.isRomanized(it.plainText) } ?: false
    }

    /** 同時抓多個候選的歌詞。 */
    fun fetchMany(list: List<Scored>, max: Int): List<Preview> {
        if (list.isEmpty()) return emptyList()
        val take = list.take(max)
        val pool = Executors.newFixedThreadPool(minOf(6, take.size))
        try {
            val fs = take.map { sc ->
                pool.submit(Callable {
                    try { fetchFor(sc.c) } catch (e: Exception) { log("  抓取失敗 ${sc.c.source}：${e.message}"); null }
                })
            }
            return take.mapIndexed { i, sc -> Preview(sc, try { fs[i].get(20, TimeUnit.SECONDS) } catch (_: Exception) { null }) }
        } finally {
            pool.shutdownNow()
        }
    }

    /** 歌詞品質：有時間軸 > 有中文翻譯 > 原文；羅馬拼音（韓文 / 日文拼音）扣分。 */
    private fun quality(p: Preview): Double {
        val l = p.lyrics ?: return -100.0
        var q = p.s.score * 3
        if (l.synced) q += 3
        if (l.hasTranslation) q += 1.5
        if (p.romanized) q -= 2.5
        return q
    }

    /** 抓分數接近的幾個候選，挑品質最好的。 */
    fun pick(ranked: List<Scored>): Lyrics? {
        val good = ranked.filter { it.score >= ACCEPT }
        if (good.isEmpty()) return null
        val top = good.first().score
        val previews = fetchMany(good.filter { it.score >= top - 0.25 }, 8).filter { it.lyrics != null }
        previews.forEach { log("  品質 ${"%.2f".format(quality(it))} [${it.s.c.source}] ${it.s.c.title} 同步=${it.lyrics!!.synced} 翻譯=${it.lyrics.hasTranslation} 文字=${it.script}") }
        val best = previews.maxByOrNull { quality(it) } ?: return null
        return finish(best.lyrics!!, previews.filter { it !== best }.mapNotNull { it.lyrics })
    }

    /** 補翻譯 + 轉繁體（自動挑選與手動選擇共用）。 */
    fun finish(lyrics: Lyrics, others: List<Lyrics> = emptyList()): Lyrics {
        var result = lyrics
        if (TextUtil.needsTranslation(result) && !result.hasTranslation) {
            if (TextUtil.isRomanized(result.plainText)) {
                log("  這是羅馬拼音歌詞，不做機器翻譯")
            } else {
                result = borrowTranslation(result, others) ?: machineTranslate(result)
            }
        }
        return toTraditional(result)
    }

    fun fetch(c: Candidate): Lyrics? = fetchFor(c)?.let { finish(it) }

    /** 手動換歌詞：搜尋全部來源並抓每一個的歌詞預覽。 */
    fun previewAll(title: String, artist: String, durationMs: Long): List<Preview> {
        val ranked = searchAll(title, artist, durationMs)
        val alt = TextUtil.preferCjk(title)
        val more = if (alt != title) searchAll(alt, TextUtil.preferCjk(artist), durationMs) else emptyList()
        val all = (ranked + more).distinctBy { it.c.source + "|" + it.c.id }.sortedByDescending { it.score }
        // 每個來源最多 8 筆，避免一個來源洗版
        val limited = all.groupBy { it.c.source }.values.flatMap { it.take(8) }.sortedByDescending { it.score }
        return fetchMany(limited, 24)
    }

    private fun fetchFor(c: Candidate): Lyrics? = sources.firstOrNull { it.name == c.source }?.fetch(c)

    /** 從其他來源（同一首歌）借中文翻譯，依時間對齊。 */
    private fun borrowTranslation(base: Lyrics, others: List<Lyrics>): Lyrics? {
        if (!base.synced) return null
        for (l in others) {
            if (!l.hasTranslation || !l.synced) continue
            val trans = l.lines.filter { !it.translation.isNullOrBlank() }
            var hit = 0
            val merged = base.lines.map { line ->
                if (line.text.isBlank()) return@map line
                val near = trans.minByOrNull { kotlin.math.abs(it.timeMs - line.timeMs) }
                if (near != null && kotlin.math.abs(near.timeMs - line.timeMs) <= 1500 &&
                    TextUtil.similarity(near.text, line.text) >= 0.5
                ) { hit++; line.copy(translation = near.translation) } else line
            }
            val textLines = base.lines.count { it.text.isNotBlank() }
            log("  ${l.source} 翻譯對上 $hit/$textLines 行")
            if (textLines > 0 && hit * 10 >= textLines * 6) {
                log("  借用 ${l.source} 的翻譯（對上 $hit/$textLines 行）")
                return base.copy(lines = merged, translationSource = l.source)
            }
        }
        return null
    }

    private fun machineTranslate(l: Lyrics): Lyrics {
        val tr = translator ?: return l
        return try {
            val res = tr(l.lines.map { it.text })
            if (res.none { it != null }) return l
            log("  使用 Google 翻譯")
            l.copy(lines = l.lines.mapIndexed { i, line -> line.copy(translation = res.getOrNull(i)?.takeIf { it.isNotBlank() && it != line.text }) },
                translationSource = "Google 翻譯")
        } catch (e: Exception) {
            log("  翻譯失敗：${e.message}")
            l
        }
    }

    private fun toTraditional(l: Lyrics): Lyrics {
        val z = zh ?: return l
        val isZh = !TextUtil.needsTranslation(l)
        return l.copy(lines = l.lines.map { line ->
            line.copy(
                text = if (isZh) z.toTw(line.text) else line.text,
                translation = line.translation?.let { z.toTw(it) },
            )
        })
    }

    companion object {
        const val ACCEPT = 0.55

        fun score(c: Candidate, title: String, artist: String, durationMs: Long, conv: (String) -> String = { it }): Double {
            val t = TextUtil.similarity(conv(c.title), conv(title))
            val a = if (artist.isBlank()) 0.5 else TextUtil.similarity(conv(c.artist), conv(artist))
            var s = t * 0.6 + a * 0.3
            if (durationMs > 0 && c.durationMs > 0) {
                val diff = kotlin.math.abs(c.durationMs - durationMs)
                s += when {
                    diff <= 3000 -> 0.15
                    diff <= 8000 -> 0.08
                    diff <= 20000 -> 0.0
                    else -> -0.25
                }
            } else s += 0.05
            if (c.inlineSynced != null) s += 0.02
            return s
        }
    }
}
