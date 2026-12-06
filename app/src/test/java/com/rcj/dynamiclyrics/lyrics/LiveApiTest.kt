package com.rcj.dynamiclyrics.lyrics

import org.junit.Assume.assumeTrue
import org.junit.Test

/** 實際連線測試（CI 設 LIVE=1 才跑），結果印在紀錄裡。 */
class LiveApiTest {
    private fun live() = assumeTrue(System.getProperty("live") == "1")
    private val z by lazy { ZhConverter.load(java.io.File("src/main/assets/s2tw.txt").inputStream()) }

    private fun tryFind(title: String, artist: String, dur: Long) {
        val f = LyricsFinder(zh = z, log = { println(it) })
        val l = f.find(title, artist, dur)
        println("== $title：${l?.source} 同步=${l?.synced} 翻譯=${l?.translationSource} 行數=${l?.lines?.size}")
        l?.lines?.filter { it.text.isNotBlank() }?.drop(2)?.take(4)?.forEach { println("   ${it.timeMs}ms ${it.text} / ${it.translation}") }
    }

    @Test fun sources() {
        live()
        for (s in listOf(NetEase, QQMusic, LrcLib)) {
            try {
                val c = s.search("晴天", "周杰倫", 269_000)
                println("${s.name} 搜尋 ${c.size} 筆：${c.take(3).joinToString { it.title + "/" + it.artist }}")
                c.firstOrNull()?.let { println("${s.name} 歌詞行數 ${s.fetch(it)?.lines?.size}") }
            } catch (e: Exception) {
                println("${s.name} 失敗：$e")
            }
        }
        println("Google：" + GoogleTranslate.translate("Never gonna give you up"))
    }

    @Test fun endToEnd() {
        live()
        tryFind("周杰倫 Jay Chou【晴天】Official MV", "周杰倫 Jay Chou", 269_000)
        tryFind("Rick Astley - Never Gonna Give You Up (Official Video) (4K Remaster)", "Rick Astley", 213_000)
        tryFind("YOASOBI「アイドル」 Official Music Video", "Ayase / YOASOBI", 213_000)
        tryFind("Shape of You", "Ed Sheeran", 233_000)
    }
}
