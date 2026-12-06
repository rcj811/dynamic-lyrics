package com.rcj.dynamiclyrics.lyrics

import java.io.InputStream
import java.text.Normalizer

/** 語言判斷、標題清理、字串相似度（純 Kotlin）。 */
object TextUtil {

    enum class Lang { CHINESE, JAPANESE, KOREAN, OTHER }

    fun detect(text: String): Lang {
        var han = 0
        var kana = 0
        var hangul = 0
        var latin = 0
        for (c in text) {
            when (Character.UnicodeBlock.of(c)) {
                Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS, Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A -> han++
                Character.UnicodeBlock.HIRAGANA, Character.UnicodeBlock.KATAKANA -> kana++
                Character.UnicodeBlock.HANGUL_SYLLABLES, Character.UnicodeBlock.HANGUL_JAMO -> hangul++
                else -> if (c in 'a'..'z' || c in 'A'..'Z') latin++
            }
        }
        val total = han + kana + hangul + latin
        if (total == 0) return Lang.OTHER
        if (kana >= 3 && kana * 20 >= total) return Lang.JAPANESE
        if (hangul >= 3 && hangul * 5 >= total) return Lang.KOREAN
        // 中文歌常夾英文，漢字超過三成就算中文
        if (han * 10 >= total * 3) return Lang.CHINESE
        return Lang.OTHER
    }

    fun needsTranslation(lyrics: Lyrics): Boolean = detect(lyrics.plainText) != Lang.CHINESE

    // 韓文羅馬拼音（Revised Romanization）與日文羅馬字的音節
    private val koSyllable = "(?:kk|tt|pp|ss|jj|ch|g|n|d|r|l|m|b|s|j|k|t|p|h)?(?:yae|yeo|wae|ae|ya|eo|ye|wa|oe|yo|wo|we|wi|yu|eu|ui|a|e|o|u|i)(?:ng|k|n|t|l|m|p|g|d|b|s|r)?"
    private val jaSyllable = "(?:kk|ss|tt|pp|ky|gy|sh|ch|ts|ny|hy|my|ry|by|py|k|s|t|n|h|f|m|y|r|w|g|z|j|d|b|p)?(?:a|i|u|e|o)n?"
    private val koWord = Regex("^(?:$koSyllable)+$")
    private val jaWord = Regex("^(?:$jaSyllable)+$")
    private val commonEnglish = setOf(
        "i", "a", "the", "you", "me", "my", "to", "and", "is", "it", "in", "on", "of", "we", "be", "so", "no", "go", "oh", "baby",
        "love", "yeah", "na", "la", "ooh", "uh", "hey", "do", "up", "all", "for", "your", "that", "this", "with", "know", "just",
    )

    /** 判斷是不是「用英文字母拼的韓文 / 日文」歌詞（例如一串 gana dara maba 這樣的拼音字）。 */
    fun isRomanized(text: String): Boolean {
        val words = Regex("[A-Za-z']+").findAll(text).map { it.value.lowercase().replace("'", "") }.filter { it.isNotEmpty() }.toList()
        if (words.size < 15) return false
        // 原文本身有韓文 / 日文字就不算
        val l = detect(text)
        if (l == Lang.KOREAN || l == Lang.JAPANESE || l == Lang.CHINESE) return false
        val content = words.filter { it !in commonEnglish }
        if (content.size < 10) return false
        val ko = content.count { koWord.matches(it) }
        val ja = content.count { jaWord.matches(it) }
        return maxOf(ko, ja) * 100 >= content.size * 72
    }

    /** 給清單顯示的文字種類。 */
    fun scriptLabel(text: String): String = when (detect(text)) {
        Lang.CHINESE -> "中文"
        Lang.JAPANESE -> "日文"
        Lang.KOREAN -> "韓文"
        Lang.OTHER -> if (isRomanized(text)) "羅馬拼音" else "英文/其他"
    }

    // ---------------- 標題清理 ----------------

    data class Query(val title: String, val artist: String)

    private val junkWords = listOf(
        "official music video", "official video", "official mv", "official audio", "official lyric video", "official lyrics video",
        "lyric video", "lyrics video", "music video", "visualizer", "official", "lyrics", "lyric", "audio", "mv", "m/v", "hd", "hq", "4k",
        "remastered", "remaster", "live", "官方完整版", "官方版", "官方", "完整版", "高音質", "動態歌詞", "动态歌词", "歌詞版", "歌词版",
        "歌詞", "歌词", "中文字幕", "中字", "字幕", "pinyin", "lyrics/pinyin", "karaoke", "伴奏", "純享版", "纯享版",
    )

    /** 把 YouTube 標題「周杰倫 Jay Chou【晴天】Official MV」整理成可搜尋的歌名 / 歌手。 */
    fun cleanQuery(rawTitle: String, rawArtist: String): Query {
        var title = rawTitle.trim()
        var artist = rawArtist.trim()
            .removeSuffix(" - Topic").removeSuffix("- Topic")
            .replace(Regex("""(?i)\s*(official|vevo|官方頻道|官方频道|channel)\s*$"""), "")
            .replace(Regex("""(?i)vevo$"""), "")
            .trim()

        // 「XXX【歌名】」或「XXX《歌名》」：括號內就是歌名
        val bracketTitle = Regex("""[【《「『]([^】》」』]+)[】》」』]""").findAll(title)
            .map { it.groupValues[1].trim() }
            .firstOrNull { inner -> !isJunk(inner) }
        if (bracketTitle != null) {
            val outside = title.replace(Regex("""[【《「『][^】》」』]*[】》」』]"""), " ")
            val outsideClean = stripJunk(outside).trim(' ', '-', '|', '/', '_')
            title = bracketTitle
            if (outsideClean.isNotBlank() && (artist.isBlank() || containsLoose(artist, outsideClean))) artist = outsideClean
        } else {
            title = stripJunk(title)
            // 「歌手 - 歌名」
            val parts = title.split(Regex("""\s+[-–—|｜]\s+""")).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 2) {
                val a = parts[0]
                val t = parts.subList(1, parts.size).joinToString(" ")
                if (artist.isBlank() || similarity(a, artist) >= 0.3 || containsLoose(artist, a) || containsLoose(a, artist)) {
                    artist = a
                    title = t
                } else if (similarity(t, artist) >= 0.3 || containsLoose(t, artist)) {
                    title = a
                } else {
                    artist = a
                    title = t
                }
            }
        }
        title = stripJunk(title)
            .replace(Regex("""(?i)\s*[(\[（]?\s*\b(feat\.?|ft\.?|featuring)\s+[^)\]）]*[)\]）]?"""), "")
            .trim(' ', '-', '|', '"', '\'', '“', '”')
        artist = artist.replace(Regex("""(?i)\s+(feat\.?|ft\.?|featuring|&|x|×)\s+.*$"""), "")
            .replace(Regex("""\s*[,、/／]\s*.*$"""), "").trim()
        return Query(title.ifBlank { rawTitle.trim() }, artist)
    }

    /** 「晴天 Sunny Day」「周杰倫 Jay Chou」→ 只留中日文部分，搜尋比較準。 */
    fun preferCjk(s: String): String {
        val m = Regex("""^([\p{IsHan}\p{IsHiragana}\p{IsKatakana}\p{IsHangul}][\p{IsHan}\p{IsHiragana}\p{IsKatakana}\p{IsHangul}0-9 ・·]*?)\s+[A-Za-z][A-Za-z0-9 '’.&!?-]*$""").find(s.trim())
        return m?.groupValues?.get(1)?.trim() ?: s
    }

    private fun isJunk(s: String): Boolean {
        val t = s.lowercase().trim()
        if (t.isEmpty()) return true
        val stripped = stripJunk(t)
        return stripped.isBlank()
    }

    private fun stripJunk(s: String): String {
        var t = s
        // 括號內只有垃圾字就整個拿掉
        t = t.replace(Regex("""[(\[（【《「]([^)\]）】》」]*)[)\]）】》」]""")) { m ->
            val inner = m.groupValues[1]
            var x = inner.lowercase()
            for (w in junkWords) x = x.replace(w, " ")
            if (x.replace(Regex("""[\s\-_/|.:：,，·0-9]"""), "").isEmpty()) " " else m.value
        }
        for (w in junkWords.filter { it.length >= 4 || it.any { c -> c.code > 127 } }) {
            val ascii = w.all { it.code < 128 }
            t = t.replace(Regex("(?i)" + (if (ascii) "\\b" else "") + Regex.escape(w) + (if (ascii) "\\b" else "")), " ")
        }
        t = t.replace(Regex("""(?i)\b(mv|hd|4k|hq)\b"""), " ")
        return t.replace(Regex("""\s+"""), " ").trim(' ', '-', '|', '｜', '/', '_', ':')
    }

    // ---------------- 相似度 ----------------

    fun normalize(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFKC)
        return n.replace(Regex("""[(\[（【].*?[)\]）】]"""), " ")
            .filter { it.isLetterOrDigit() }
    }

    private fun containsLoose(a: String, b: String): Boolean {
        val x = normalize(a)
        val y = normalize(b)
        return x.isNotEmpty() && y.isNotEmpty() && (x.contains(y) || y.contains(x))
    }

    /** 0~1，以雙字元組 Dice 係數計算，含包含關係加分。 */
    fun similarity(a: String, b: String): Double {
        val x = normalize(a)
        val y = normalize(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0
        if (x.contains(y) || y.contains(x)) return 0.85
        if (x.length < 2 || y.length < 2) return 0.0
        val bx = x.windowed(2).groupingBy { it }.eachCount().toMutableMap()
        var inter = 0
        for (g in y.windowed(2)) {
            val c = bx[g] ?: 0
            if (c > 0) { inter++; bx[g] = c - 1 }
        }
        return 2.0 * inter / (x.length - 1 + y.length - 1)
    }
}

/** 簡體 → 台灣正體（最長詞優先比對，字典來自 zhconv / MediaWiki）。 */
class ZhConverter(map: Map<String, String>) {
    private val dict = HashMap(map)
    private val maxLen = map.keys.maxOfOrNull { it.length } ?: 1

    fun toTw(s: String): String {
        if (s.isEmpty()) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            var matched = false
            var len = minOf(maxLen, s.length - i)
            while (len > 0) {
                val v = dict[s.substring(i, i + len)]
                if (v != null) {
                    sb.append(v)
                    i += len
                    matched = true
                    break
                }
                len--
            }
            if (!matched) {
                sb.append(s[i])
                i++
            }
        }
        return sb.toString()
    }

    companion object {
        fun load(input: InputStream): ZhConverter {
            val map = HashMap<String, String>(20000)
            input.bufferedReader(Charsets.UTF_8).useLines { seq ->
                for (line in seq) {
                    val tab = line.indexOf('\t')
                    if (tab > 0) map[line.substring(0, tab)] = line.substring(tab + 1)
                }
            }
            return ZhConverter(map)
        }
    }
}
