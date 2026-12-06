package com.rcj.dynamiclyrics.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcTest {
    @Test fun parsesBasicTimestamps() {
        val p = Lrc.parse("[ti:測試歌名]\n[00:12.34]測試歌詞第一行\n[01:02.5]測試歌詞第二行\n[00:05]前奏")
        assertEquals(3, p.size)
        assertEquals(5000L, p[0].first)
        assertEquals(12340L, p[1].first)
        assertEquals("測試歌詞第一行", p[1].second)
        assertEquals(62500L, p[2].first)
    }

    @Test fun multipleTagsOnOneLine() {
        val p = Lrc.parse("[00:10.00][00:40.000]副歌")
        assertEquals(listOf(10000L to "副歌", 40000L to "副歌"), p)
    }

    @Test fun offsetAndWordTags() {
        val p = Lrc.parse("[offset:500]\n[00:10.00]<00:10.00>Hello <00:10.50>world")
        assertEquals(9500L, p[0].first)
        assertEquals("Hello world", p[0].second)
    }

    @Test fun buildMergesTranslationAndSkipsCredits() {
        val l = Lrc.build(
            "[00:00.00]作词 : 某人\n[00:01.00]作曲 : 某人\n[00:10.00]Hello\n[00:15.00]World\n[00:20.00]\n[00:21.00]\n[00:30.00]End",
            "[00:10.10]你好\n[00:15.00]世界\n[00:30.00]//",
            "網易雲",
        )
        assertNotNull(l)
        l!!
        assertTrue(l.synced)
        assertEquals(listOf("Hello", "World", "", "End"), l.lines.map { it.text })
        assertEquals("你好", l.lines[0].translation)
        assertEquals("世界", l.lines[1].translation)
        assertNull(l.lines[3].translation)
        assertEquals("網易雲", l.translationSource)
    }

    @Test fun plainLyricsWithoutTime() {
        val l = Lrc.build("line one\nline two", null, "X")!!
        assertFalse(l.synced)
        assertEquals(2, l.lines.size)
    }

    @Test fun indexAndProgress() {
        val lines = listOf(LyricLine(1000, "一二三四"), LyricLine(5000, "abc def"), LyricLine(9000, "end"))
        assertEquals(-1, Lrc.indexAt(lines, 500))
        assertEquals(0, Lrc.indexAt(lines, 1000))
        assertEquals(0, Lrc.indexAt(lines, 4999))
        assertEquals(1, Lrc.indexAt(lines, 5000))
        assertEquals(2, Lrc.indexAt(lines, 99999))
        assertEquals(0f, Lrc.progress(lines, 0, 1000), 0.001f)
        assertEquals(1f, Lrc.progress(lines, 0, 4900), 0.001f)
        val mid = Lrc.progress(lines, 0, 2000)
        assertTrue(mid > 0.2f && mid < 0.8f)
    }
}
