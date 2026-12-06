package com.rcj.dynamiclyrics.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class FinderTest {
    private class Fake(override val name: String, val cands: List<Candidate>, val lyrics: Map<String, Lyrics?>) : LyricSource {
        override fun search(title: String, artist: String, durationMs: Long) = cands
        override fun fetch(c: Candidate) = lyrics[c.id] ?: c.inlineSynced?.let { Lrc.build(it, null, name) }
    }

    private val lrcEn = "[00:10.00]Hello there\n[00:15.00]General Kenobi\n[00:20.00]You are a bold one"

    @Test fun picksBestSyncedAndBorrowsTranslation() {
        val lrclib = Fake("LRCLIB", listOf(Candidate("LRCLIB", "a", "Hello Song", "Obi", 200_000, inlineSynced = lrcEn)), emptyMap())
        val ne = Fake("網易雲", listOf(Candidate("網易雲", "n1", "Hello Song", "Obi", 201_000)),
            mapOf("n1" to Lrc.build(lrcEn.replace("[00:10.00]", "[00:10.30]"), "[00:10.30]你好\n[00:15.00]將軍\n[00:20.00]你真大膽", "網易雲")))
        val f = LyricsFinder(listOf(lrclib, ne), translator = null)
        val l = f.find("Obi - Hello Song (Official Video)", "Obi", 200_000)
        assertNotNull(l)
        assertEquals("將軍", l!!.lines[1].translation)
    }

    @Test fun usesMachineTranslationWhenNoneAvailable() {
        val lrclib = Fake("LRCLIB", listOf(Candidate("LRCLIB", "a", "Hello Song", "Obi", 200_000, inlineSynced = lrcEn)), emptyMap())
        val f = LyricsFinder(listOf(lrclib), translator = { lines -> lines.map { "譯:$it" } })
        val l = f.find("Hello Song", "Obi", 200_000)!!
        assertEquals("譯:Hello there", l.lines[0].translation)
        assertEquals("Google 翻譯", l.translationSource)
    }

    @Test fun rejectsWrongDuration() {
        val src = Fake("LRCLIB", listOf(Candidate("LRCLIB", "a", "Other", "Nobody", 90_000, inlineSynced = lrcEn)), emptyMap())
        val f = LyricsFinder(listOf(src), translator = null)
        assertEquals(null, f.find("Hello Song", "Obi", 200_000))
    }

    @Test fun convertsChineseToTraditional() {
        val ne = Fake("網易雲", listOf(Candidate("網易雲", "n1", "晴天", "周杰伦", 269_000)),
            mapOf("n1" to Lrc.build("[00:29.35]故事的小黄花\n[00:33.00]从出生那年就飘着", null, "網易雲")))
        val z = ZhConverter.load(java.io.File("src/main/assets/s2tw.txt").inputStream())
        val f = LyricsFinder(listOf(ne), zh = z, translator = { error("不該翻譯中文歌") })
        val l = f.find("周杰倫 Jay Chou【晴天】Official MV", "周杰倫 Jay Chou", 269_500)!!
        assertEquals("故事的小黃花", l.lines[0].text)
    }
}
