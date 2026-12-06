package com.rcj.dynamiclyrics.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextTest {
    private fun q(t: String, a: String) = TextUtil.cleanQuery(t, a)

    @Test fun cleansYoutubeTitles() {
        assertEquals(TextUtil.Query("晴天", "周杰倫 Jay Chou"), q("周杰倫 Jay Chou【晴天 Sunny Day】Official MV", "周杰倫 Jay Chou").let { it.copy(title = it.title.substringBefore(" Sunny")) })
        val r = q("Rick Astley - Never Gonna Give You Up (Official Video) (4K Remaster)", "Rick Astley")
        assertEquals("Never Gonna Give You Up", r.title)
        assertEquals("Rick Astley", r.artist)
        val r2 = q("YOASOBI「アイドル」 Official Music Video", "Ayase / YOASOBI")
        assertEquals("アイドル", r2.title)
        val r3 = q("Shape of You", "Ed Sheeran - Topic")
        assertEquals("Shape of You", r3.title)
        assertEquals("Ed Sheeran", r3.artist)
        val r4 = q("Blinding Lights (feat. Someone) [Lyrics]", "The Weeknd")
        assertEquals("Blinding Lights", r4.title)
        val r5 = q("告五人 Accusefive【愛人錯過 Somewhere In Time】Official Music Video", "告五人 Accusefive")
        assertTrue(r5.title.startsWith("愛人錯過"))
    }

    @Test fun detectsLanguage() {
        assertEquals(TextUtil.Lang.CHINESE, TextUtil.detect("這是第一行測試文字 這是第二行測試文字 oh yeah"))
        assertEquals(TextUtil.Lang.JAPANESE, TextUtil.detect("これはテスト用の文章です ひらがなとカタカナ"))
        assertEquals(TextUtil.Lang.KOREAN, TextUtil.detect("이것은 테스트 문장입니다 가짜 데이터"))
        assertEquals(TextUtil.Lang.OTHER, TextUtil.detect("this is a mock english line for tests"))
    }

    @Test fun similarity() {
        assertEquals(1.0, TextUtil.similarity("Shape of You", "shape of you"), 0.001)
        assertTrue(TextUtil.similarity("周杰倫", "周杰倫 Jay Chou") >= 0.8)
        assertTrue(TextUtil.similarity("Hello", "Goodbye") < 0.3)
    }

    @Test fun zhConverterLongestMatch() {
        val z = ZhConverter(mapOf("软" to "軟", "件" to "件", "软件" to "軟體", "说" to "說", "后" to "後", "皇后" to "皇后"))
        assertEquals("軟體說", z.toTw("软件说"))
        assertEquals("皇后之後", z.toTw("皇后之后"))
    }

    @Test fun zhConverterRealDictionary() {
        val f = java.io.File("src/main/assets/s2tw.txt")
        val z = ZhConverter.load(f.inputStream())
        assertEquals("這是測試說明", z.toTw("这是测试说明"))
        assertEquals("軟體", z.toTw("软件"))
    }

    /** 程式產生的假拼音字（沒有任何真實歌詞）。 */
    private fun mockRomanized(n: Int): String {
        val syl = listOf("ga", "na", "da", "ra", "ma", "ba", "sa", "ja", "ha", "ki", "ni", "di", "ri", "mi", "bi", "si", "ji", "hi", "geo", "neo", "deo")
        return (0 until n).joinToString(" ") { i -> syl[i % syl.size] + syl[(i * 7 + 3) % syl.size] + if (i % 3 == 0) "yo" else "" }
    }

    private fun mockEnglish(n: Int) = (0 until n).joinToString(" ") { "mock english sentence number $it for testing only" }

    @Test fun detectsRomanizedText() {
        assertTrue(TextUtil.isRomanized(mockRomanized(40)))
        assertEquals("羅馬拼音", TextUtil.scriptLabel(mockRomanized(40)))
    }

    @Test fun englishIsNotRomanized() {
        assertFalse(TextUtil.isRomanized(mockEnglish(10)))
        assertEquals("英文/其他", TextUtil.scriptLabel(mockEnglish(10)))
        assertFalse(TextUtil.isRomanized("too short"))
    }

    @Test fun nativeScriptIsNotRomanized() {
        assertFalse(TextUtil.isRomanized("이것은 테스트 문장입니다 가짜 데이터 ".repeat(10)))
        assertEquals("韓文", TextUtil.scriptLabel("이것은 테스트 문장입니다 가짜 데이터"))
    }
}
