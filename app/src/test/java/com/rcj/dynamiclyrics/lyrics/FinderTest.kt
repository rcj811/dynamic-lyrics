package com.rcj.dynamiclyrics.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FinderTest {
    private class Fake(override val name: String, val cands: List<Candidate>, val lyrics: Map<String, Lyrics?>) : LyricSource {
        override fun search(title: String, artist: String, durationMs: Long) = cands
        override fun fetch(c: Candidate) = lyrics[c.id] ?: c.inlineSynced?.let { Lrc.build(it, null, name) }
    }

    private val lrcEn = "[00:10.00]Mock line one\n[00:15.00]Mock line two\n[00:20.00]Mock line three"

    @Test fun picksBestSyncedAndBorrowsTranslation() {
        val lrclib = Fake("LRCLIB", listOf(Candidate("LRCLIB", "a", "Hello Song", "Obi", 200_000, inlineSynced = lrcEn)), emptyMap())
        val ne = Fake("網易雲", listOf(Candidate("網易雲", "n1", "Hello Song", "Obi", 201_000)),
            mapOf("n1" to Lrc.build(lrcEn.replace("[00:10.00]", "[00:10.30]"), "[00:10.30]模擬翻譯一\n[00:15.00]模擬翻譯二\n[00:20.00]模擬翻譯三", "網易雲")))
        val f = LyricsFinder(listOf(lrclib, ne), translator = null)
        val l = f.find("Obi - Hello Song (Official Video)", "Obi", 200_000)
        assertNotNull(l)
        assertEquals("模擬翻譯二", l!!.lines[1].translation)
    }

    @Test fun usesMachineTranslationWhenNoneAvailable() {
        val lrclib = Fake("LRCLIB", listOf(Candidate("LRCLIB", "a", "Hello Song", "Obi", 200_000, inlineSynced = lrcEn)), emptyMap())
        val f = LyricsFinder(listOf(lrclib), translator = { lines -> lines.map { "譯:$it" } })
        val l = f.find("Hello Song", "Obi", 200_000)!!
        assertEquals("譯:Mock line one", l.lines[0].translation)
        assertEquals("Google 翻譯", l.translationSource)
    }

    @Test fun rejectsWrongDuration() {
        val src = Fake("LRCLIB", listOf(Candidate("LRCLIB", "a", "Other", "Nobody", 90_000, inlineSynced = lrcEn)), emptyMap())
        val f = LyricsFinder(listOf(src), translator = null)
        assertEquals(null, f.find("Hello Song", "Obi", 200_000))
    }

    @Test fun convertsChineseToTraditional() {
        val ne = Fake("網易雲", listOf(Candidate("網易雲", "n1", "晴天", "周杰伦", 269_000)),
            mapOf("n1" to Lrc.build("[00:29.35]测试歌词一\n[00:33.00]测试歌词二", null, "網易雲")))
        val z = ZhConverter.load(java.io.File("src/main/assets/s2tw.txt").inputStream())
        val f = LyricsFinder(listOf(ne), zh = z, translator = { error("不該翻譯中文歌") })
        val l = f.find("周杰倫 Jay Chou【晴天】Official MV", "周杰倫 Jay Chou", 269_500)!!
        assertEquals("測試歌詞一", l.lines[0].text)
    }

    private fun mockRomanizedLrc(): String {
        val syl = listOf("ga", "na", "da", "ra", "ma", "ba", "sa", "ja", "ha", "ki", "ni", "di")
        return (0 until 24).joinToString("\n") { i -> "[%02d:%02d.00]".format(i / 6, (i % 6) * 10) + syl[i % 12] + syl[(i * 5 + 1) % 12] + " " + syl[(i * 7 + 2) % 12] + "yo " + syl[(i + 4) % 12] + syl[i % 12] }
    }

    @Test fun prefersNativeScriptOverRomanizedAndSkipsMachineTranslation() {
        val ko = "이것은 가짜 가사"
        val native = Lrc.build((0 until 24).joinToString("\n") { i -> "[%02d:%02d.00]$ko $i".format(i / 6, (i % 6) * 10) }, null, "QQ音樂")!!
        val roman = Lrc.build(mockRomanizedLrc(), null, "LRCLIB")!!
        val a = Fake("LRCLIB", listOf(Candidate("LRCLIB", "r", "Mock Song", "Mock Artist", 200_000)), mapOf("r" to roman))
        val b = Fake("QQ音樂", listOf(Candidate("QQ音樂", "k", "Mock Song", "Mock Artist", 200_000)), mapOf("k" to native))
        var translatorCalls = 0
        val f = LyricsFinder(listOf(a, b), translator = { translatorCalls++; it.map { "譯" } })
        val l = f.find("Mock Song", "Mock Artist", 200_000)!!
        assertEquals("QQ音樂", l.source)
        assertTrue(l.lines[0].text.startsWith("이것은"))
    }

    @Test fun romanizedOnlyIsNotMachineTranslated() {
        val roman = Lrc.build(mockRomanizedLrc(), null, "LRCLIB")!!
        val a = Fake("LRCLIB", listOf(Candidate("LRCLIB", "r", "Mock Song", "Mock Artist", 200_000)), mapOf("r" to roman))
        var calls = 0
        val l = LyricsFinder(listOf(a), translator = { calls++; it.map { "譯" } }).find("Mock Song", "Mock Artist", 200_000)!!
        assertEquals(0, calls)
        assertEquals(false, l.hasTranslation)
    }

    @Test fun previewAllListsEverySource() {
        val a = Fake("LRCLIB", listOf(Candidate("LRCLIB", "1", "Mock Song", "Mock Artist", 200_000, inlineSynced = lrcEn)), emptyMap())
        val b = Fake("網易雲", listOf(Candidate("網易雲", "2", "Mock Song", "Mock Artist", 200_000)), mapOf("2" to Lrc.build(lrcEn, "[00:10.00]模擬翻譯一", "網易雲")))
        val c = Fake("QQ音樂", listOf(Candidate("QQ音樂", "3", "Mock Song", "Mock Artist", 200_000)), mapOf("3" to null))
        val all = LyricsFinder(listOf(a, b, c), translator = null).previewAll("Mock Song", "Mock Artist", 200_000)
        assertEquals(setOf("LRCLIB", "網易雲", "QQ音樂"), all.map { it.s.c.source }.toSet())
        assertEquals(null, all.first { it.s.c.source == "QQ音樂" }.lyrics)
        assertEquals(true, all.first { it.s.c.source == "網易雲" }.lyrics!!.hasTranslation)
    }
}
