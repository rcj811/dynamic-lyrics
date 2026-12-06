package com.rcj.dynamiclyrics.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsersTest {
    @Test fun netEase() {
        val search = """{"result":{"songs":[{"id":186016,"name":"晴天","artists":[{"name":"周杰伦"}],"duration":269000}]},"code":200}"""
        val c = NetEase.parseSearch(search)
        assertEquals("186016", c[0].id)
        assertEquals("周杰伦", c[0].artist)
        assertEquals(269000L, c[0].durationMs)
        val lyric = """{"lrc":{"lyric":"[00:29.35]测试歌词一\n[00:33.00]测试歌词二\n"},"tlyric":{"lyric":""},"code":200}"""
        val l = NetEase.parseLyric(lyric)!!
        assertEquals(2, l.lines.size)
    }

    @Test fun qq() {
        val search = """callback({"data":{"song":{"list":[{"songmid":"0039MnYb0qxYhV","songname":"晴天","singer":[{"name":"周杰伦"}],"interval":269}]}}})"""
        val c = QQMusic.parseSearch(search)
        assertEquals("0039MnYb0qxYhV", c[0].id)
        assertEquals(269000L, c[0].durationMs)
        val lyric = """MusicJsonCallback({"retcode":0,"lyric":"[00&#58;29&#46;35]Mock line one&#10;[00&#58;33&#46;00]Mock line two","trans":"[00&#58;29&#46;35]模擬翻譯一&#10;[00&#58;33&#46;00]模擬翻譯二"})"""
        val l = QQMusic.parseLyric(lyric)!!
        assertEquals("Mock line one", l.lines[0].text)
        assertEquals("模擬翻譯一", l.lines[0].translation)
    }

    @Test fun lrclib() {
        val body = """[{"id":1,"trackName":"Shape of You","artistName":"Ed Sheeran","duration":233.7,"syncedLyrics":"[00:09.00]Mock synced line one","plainLyrics":"Mock plain line one"}]"""
        val c = LrcLib.parseSearch(body)
        assertEquals(233700L, c[0].durationMs)
        val l = LrcLib.fetch(c[0])
        assertNotNull(l)
        assertTrue(l!!.synced)
    }

    @Test fun google() {
        assertEquals("你好\n世界", GoogleTranslate.parse("""[[["你好\n","Hello\n",null,null,10],["世界","World",null,null,10]],null,"en"]"""))
    }
}
