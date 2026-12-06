package com.rcj.dynamiclyrics.lyrics

/** 一行歌詞。timeMs = 開始時間；endMs = 下一行開始（最後一行為 null）。 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
)

data class Lyrics(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val source: String,          // 例：網易雲、QQ音樂、LRCLIB
    val translationSource: String? = null,
) {
    val hasTranslation get() = lines.any { !it.translation.isNullOrBlank() }
    val plainText get() = lines.joinToString("\n") { it.text }
}

/** LRC 格式解析（純 Kotlin，方便單元測試）。 */
object Lrc {
    private val tagRegex = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val offsetRegex = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val metaRegex = Regex("""^\[(ti|ar|al|by|re|ve|length|au|la|id|kana|#)[:：].*]$""", RegexOption.IGNORE_CASE)
    private val wordTimeRegex = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")

    /** 解析出 (時間, 文字) 清單，依時間排序；沒有時間標籤回傳空清單。 */
    fun parse(text: String?): List<Pair<Long, String>> {
        if (text.isNullOrBlank()) return emptyList()
        val offset = offsetRegex.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val out = ArrayList<Pair<Long, String>>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || metaRegex.matches(line)) continue
            var rest = line
            val times = ArrayList<Long>()
            while (true) {
                val m = tagRegex.find(rest) ?: break
                if (m.range.first != 0) break
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val fracStr = m.groupValues[3]
                val frac = when (fracStr.length) {
                    0 -> 0L
                    1 -> fracStr.toLong() * 100
                    2 -> fracStr.toLong() * 10
                    else -> fracStr.take(3).toLong()
                }
                times += min * 60_000 + sec * 1000 + frac
                rest = rest.substring(m.range.last + 1)
            }
            if (times.isEmpty()) continue
            val content = clean(rest)
            for (t in times) out += (t - offset).coerceAtLeast(0) to content
        }
        out.sortBy { it.first }
        return out
    }

    /** 去掉逐字時間標籤、多餘空白。 */
    fun clean(s: String): String = s.replace(wordTimeRegex, "").replace(Regex("""\s+"""), " ").trim()

    /** 判斷是不是製作人員資訊行（網易雲常見「作词 : xxx」）。 */
    fun isCredit(text: String): Boolean {
        val t = text.replace(" ", "")
        val keys = listOf("作词", "作詞", "作曲", "编曲", "編曲", "制作人", "製作人", "词：", "曲：", "詞：", "混音", "母带", "母帶",
            "和声", "和聲", "吉他", "贝斯", "鼓：", "录音", "錄音", "监制", "監製", "出品", "OP:", "SP:", "Lyricsby", "Composedby", "Producedby")
        if (t.length > 40) return false
        return keys.any { t.startsWith(it, ignoreCase = true) } && (t.contains(":") || t.contains("："))
    }

    /** 產生同步歌詞；translation 依時間對齊（容許 ±600ms 誤差）。 */
    fun build(lrc: String?, translationLrc: String?, source: String, translationSource: String? = null): Lyrics? {
        val main = parse(lrc).filterNot { isCredit(it.second) }
        if (main.isEmpty()) {
            // 純文字歌詞（沒有時間）
            val plain = lrc?.lines()?.map { clean(it) }?.filter { it.isNotEmpty() && !metaRegex.matches(it) } ?: emptyList()
            if (plain.isEmpty()) return null
            return Lyrics(plain.map { LyricLine(0, it) }, synced = false, source = source)
        }
        val trans = parse(translationLrc).filter { it.second.isNotBlank() && it.second != "//" }
        val lines = main.map { (t, s) -> LyricLine(t, s, if (s.isBlank()) null else findNear(trans, t)) }
        val ts = if (trans.isNotEmpty() && lines.any { it.translation != null }) (translationSource ?: source) else null
        return Lyrics(dedupeBlank(lines), synced = true, source = source, translationSource = ts)
    }

    private fun findNear(list: List<Pair<Long, String>>, t: Long): String? {
        if (list.isEmpty()) return null
        var lo = 0
        var hi = list.size - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (list[mid].first < t) lo = mid + 1 else hi = mid
        }
        val cands = listOfNotNull(list.getOrNull(lo), list.getOrNull(lo - 1))
        val best = cands.minByOrNull { kotlin.math.abs(it.first - t) } ?: return null
        return if (kotlin.math.abs(best.first - t) <= 600) best.second else null
    }

    /** 連續空白行只留一行（當作間奏）。 */
    private fun dedupeBlank(lines: List<LyricLine>): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (l in lines) {
            if (l.text.isBlank() && (out.isEmpty() || out.last().text.isBlank())) continue
            out += l
        }
        while (out.isNotEmpty() && out.last().text.isBlank()) out.removeAt(out.size - 1)
        return out
    }

    /** 目前播放位置對應的行（-1 表示還沒開始）。 */
    fun indexAt(lines: List<LyricLine>, posMs: Long): Int {
        if (lines.isEmpty() || posMs < lines[0].timeMs) return -1
        var lo = 0
        var hi = lines.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (lines[mid].timeMs <= posMs) lo = mid else hi = mid - 1
        }
        return lo
    }

    /**
     * 卡拉OK 掃色進度 0~1。沒有逐字時間，用「這行大概唱多久」估算：
     * 中日韓字每字約 0.42 秒、英文每字約 0.38 秒，不超過到下一行的時間。
     */
    fun progress(lines: List<LyricLine>, index: Int, posMs: Long, durationMs: Long = 0): Float {
        val line = lines.getOrNull(index) ?: return 0f
        val next = lines.getOrNull(index + 1)?.timeMs ?: if (durationMs > line.timeMs) durationMs else line.timeMs + 6000
        val gap = (next - line.timeMs).coerceAtLeast(300)
        val sing = estimateSingMs(line.text)
        val dur = minOf(gap * 92 / 100, sing).coerceAtLeast(300)
        return ((posMs - line.timeMs).toFloat() / dur).coerceIn(0f, 1f)
    }

    fun estimateSingMs(text: String): Long {
        var cjk = 0
        var words = 0
        var inWord = false
        for (c in text) {
            if (isCjk(c)) { cjk++; inWord = false }
            else if (c.isLetterOrDigit()) { if (!inWord) words++; inWord = true }
            else inWord = false
        }
        return (cjk * 420L + words * 380L + 500L).coerceAtLeast(1200L)
    }

    fun isCjk(c: Char): Boolean {
        val b = Character.UnicodeBlock.of(c)
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            b == Character.UnicodeBlock.HIRAGANA || b == Character.UnicodeBlock.KATAKANA ||
            b == Character.UnicodeBlock.HANGUL_SYLLABLES
    }
}
