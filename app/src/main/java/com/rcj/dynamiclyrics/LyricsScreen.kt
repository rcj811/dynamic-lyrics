package com.rcj.dynamiclyrics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.rcj.dynamiclyrics.lyrics.Lrc
import com.rcj.dynamiclyrics.lyrics.LyricsFinder
import com.rcj.dynamiclyrics.lyrics.TextUtil
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

val Gold = Color(0xFFFFD54F)

/** 卡拉OK 掃色文字（progress 在繪製階段讀取，不會一直重組）。 */
@Composable
fun KaraokeText(text: String, style: TextStyle, progress: () -> Float, modifier: Modifier = Modifier, base: Color = Color.White, highlight: Color = Gold) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Box(modifier) {
        Text(text, style = style, color = base, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Text(
            text, style = style, color = highlight, textAlign = TextAlign.Center,
            onTextLayout = { layout = it },
            modifier = Modifier.fillMaxWidth().drawWithContent {
                val l = layout ?: return@drawWithContent
                val p = progress()
                if (p <= 0f) return@drawWithContent
                var total = 0f
                for (i in 0 until l.lineCount) total += l.getLineRight(i) - l.getLineLeft(i)
                var remain = total * p
                for (i in 0 until l.lineCount) {
                    if (remain <= 0f) break
                    val left = l.getLineLeft(i)
                    val w = l.getLineRight(i) - left
                    val take = minOf(w, remain)
                    clipRect(left, l.getLineTop(i), left + take, l.getLineBottom(i)) { this@drawWithContent.drawContent() }
                    remain -= take
                }
            },
        )
    }
}

@Composable
fun LyricsScreen(lockMode: Boolean, onGoSearch: () -> Unit, onGoSettings: () -> Unit) {
    val ps by NowPlaying.state.collectAsState()
    val ls by LyricsEngine.state.collectAsState()
    val settings by Prefs.settings.collectAsState()
    val track = ps.track
    val pos = remember { mutableLongStateOf(0L) }
    var offset by remember(track?.key) { mutableLongStateOf(track?.let { Prefs.offset(it.key) } ?: 0L) }
    var showPicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            pos.longValue = LyricsEngine.positionFor(NowPlaying.state.value)
            delay(40)
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B0A12))) {
        // 背景：模糊專輯封面
        track?.artUri?.let {
            AsyncImage(
                model = it, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(48.dp),
                alpha = 0.55f,
            )
        }
        Box(Modifier.fillMaxSize().background(Color(0x99000000)))

        if (track == null) {
            EmptyState(onGoSearch, onGoSettings)
            return@Box
        }

        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            // 標題
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                track.artUri?.let {
                    AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)))
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(track.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(track.artist, sourceLabel(ps.source)).filter { it.isNotBlank() }.joinToString(" · "),
                        color = Color(0xB3FFFFFF), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!lockMode) TextButton(onClick = { showPicker = true }) { Text("換歌詞", color = Gold) }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (val s = ls) {
                    is LyricsState.Found -> if (s.track.key == track.key) LyricsList(s, pos, settings) else Centered { CircularProgressIndicator(color = Gold) }
                    is LyricsState.Loading -> Centered {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = Gold)
                            Spacer(Modifier.height(12.dp))
                            Text("正在網路上尋找歌詞…", color = Color.White)
                        }
                    }
                    is LyricsState.NotFound -> Centered {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("找不到這首歌的歌詞", color = Color.White, fontSize = 18.sp)
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { showPicker = true }) { Text("手動搜尋歌詞", color = Gold) }
                            TextButton(onClick = { LyricsEngine.reload() }) { Text("重新搜尋", color = Color.White) }
                        }
                    }
                    LyricsState.Idle -> {}
                }
            }

            // 進度與控制
            val dur = track.durationMs
            if (dur > 0) {
                LinearProgressIndicator(
                    progress = { (pos.longValue - offset).toFloat() / dur },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = Gold, trackColor = Color(0x33FFFFFF),
                )
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                SmallBtn("−0.5s") { offset -= 500; Prefs.setOffset(track.key, offset) }
                IconButton(onClick = { NowPlaying.transport()?.prev() }) { Icon(painterResource(R.drawable.ic_prev), "上一首", tint = Color.White) }
                IconButton(onClick = { NowPlaying.transport()?.playPause() }, modifier = Modifier.size(56.dp)) {
                    Icon(painterResource(if (ps.playing) R.drawable.ic_pause else R.drawable.ic_play), "播放", tint = Color.White, modifier = Modifier.size(40.dp))
                }
                IconButton(onClick = { NowPlaying.transport()?.next() }) { Icon(painterResource(R.drawable.ic_next), "下一首", tint = Color.White) }
                SmallBtn("+0.5s") { offset += 500; Prefs.setOffset(track.key, offset) }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                SmallBtn(if (settings.translation) "翻譯：開" else "翻譯：關") { Prefs.update { it.copy(translation = !it.translation) } }
                SmallBtn("字 −") { Prefs.update { it.copy(lyricFont = (it.lyricFont - 2).coerceAtLeast(16)) } }
                SmallBtn("字 +") { Prefs.update { it.copy(lyricFont = (it.lyricFont + 2).coerceAtMost(44)) } }
                if (offset != 0L) SmallBtn("時間 ${if (offset > 0) "+" else ""}${offset / 1000.0}s") { offset = 0; Prefs.setOffset(track.key, 0) }
            }
        }
    }

    if (showPicker && track != null) LyricsPicker(track) { showPicker = false }
}

@Composable
private fun LyricsList(s: LyricsState.Found, pos: androidx.compose.runtime.MutableLongState, settings: AppSettings) {
    val lines = s.lyrics.lines
    val listState = rememberLazyListState()
    val index by remember(lines) { derivedStateOf { if (s.lyrics.synced) Lrc.indexAt(lines, pos.longValue) else -1 } }
    var userTouchAt by remember { mutableLongStateOf(0L) }

    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start || it is DragInteraction.Stop) userTouchAt = System.currentTimeMillis() }
    }
    LaunchedEffect(index) {
        if (index < 0 || System.currentTimeMillis() - userTouchAt < 3500) return@LaunchedEffect
        val h = listState.layoutInfo.viewportSize.height
        listState.animateScrollToItem(index + 1, -(h * 0.38f).toInt())
    }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
        item {
            Text(
                "歌詞：${s.lyrics.source}" + (s.lyrics.translationSource?.let { "　翻譯：$it" } ?: "") + if (!s.lyrics.synced) "（無時間軸）" else "",
                color = Color(0x80FFFFFF), fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 200.dp),
            )
        }
        itemsIndexed(lines) { i, line ->
            val cur = i == index
            val font = settings.lyricFont
            Column(
                Modifier.fillMaxWidth()
                    .clickable(enabled = s.lyrics.synced) {
                        NowPlaying.transport()?.seekTo((line.timeMs - Prefs.offset(s.track.key)).coerceAtLeast(0))
                    }
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val text = line.text.ifBlank { "♪ ♪ ♪" }
                if (cur) {
                    KaraokeText(
                        text, TextStyle(fontSize = (font + 4).sp, fontWeight = FontWeight.Bold, lineHeight = (font + 12).sp),
                        progress = { Lrc.progress(lines, i, pos.longValue, s.track.durationMs) },
                    )
                } else {
                    Text(
                        text, color = if (i < index) Color(0x80FFFFFF) else Color(0xB3FFFFFF), fontSize = font.sp,
                        lineHeight = (font + 8).sp, textAlign = TextAlign.Center, fontWeight = FontWeight.Medium,
                    )
                }
                if (settings.translation && !line.translation.isNullOrBlank()) {
                    Text(
                        line.translation, color = if (cur) Color(0xFFFFF3C4) else Color(0x80FFFFFF),
                        fontSize = (font * 0.68f).sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
        item { Spacer(Modifier.height(260.dp)) }
    }
}

@Composable
private fun LyricsPicker(track: Track, onDismiss: () -> Unit) {
    val q = remember(track.key) { TextUtil.cleanQuery(track.title, track.artist) }
    var title by remember { mutableStateOf(q.title) }
    var artist by remember { mutableStateOf(q.artist) }
    var results by remember { mutableStateOf<List<LyricsFinder.Preview>>(emptyList()) }
    var searched by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun search() {
        busy = true; msg = ""
        scope.launch {
            results = LyricsEngine.previews(title, artist, track.durationMs)
            searched = true
            busy = false
            if (results.isEmpty()) msg = "沒有找到歌詞，試試修改歌名或歌手"
        }
    }
    LaunchedEffect(Unit) { search() }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("關閉") } },
        title = { Text("選擇歌詞") },
        text = {
            Column {
                OutlinedTextField(title, { title = it }, label = { Text("歌名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(artist, { artist = it }, label = { Text("歌手") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { search() }, enabled = !busy) { Text("重新搜尋") }
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("  正在查詢所有來源…", fontSize = 12.sp)
                    } else if (searched && results.isNotEmpty()) Text("共 ${results.size} 份歌詞，點一下套用", fontSize = 12.sp)
                    Text(msg, fontSize = 12.sp)
                }
                LazyColumn(Modifier.height(360.dp)) {
                    itemsIndexed(results) { _, r ->
                        val l = r.lyrics ?: return@itemsIndexed
                        val sample = l.lines.map { it.text }.filter { it.isNotBlank() }.drop(3).take(2).joinToString(" / ")
                        Column(
                            Modifier.fillMaxWidth().clickable {
                                busy = true
                                scope.launch {
                                    val ok = LyricsEngine.choose(track, r, results)
                                    busy = false
                                    if (ok) onDismiss() else msg = "套用失敗，換一個試試"
                                }
                            }.padding(vertical = 8.dp)
                        ) {
                            Text(r.s.c.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val d = r.s.c.durationMs / 1000
                            Text("${r.s.c.artist} · ${r.s.c.source} · ${d / 60}:${"%02d".format(d % 60)}", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val tags = listOfNotNull(
                                if (l.synced) "同步" else "無時間軸",
                                r.script.takeIf { it.isNotEmpty() && !r.romanized },
                                if (l.hasTranslation) "附中文翻譯" else null,
                                if (r.romanized) "⚠ 羅馬拼音" else null,
                            ).joinToString("｜")
                            Text(tags, fontSize = 12.sp, color = if (r.romanized) Color(0xFFFFB74D) else Gold)
                            if (sample.isNotEmpty()) Text(sample, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = Color(0x99FFFFFF))
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun EmptyState(onGoSearch: () -> Unit, onGoSettings: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(painterResource(R.drawable.ic_lyrics), null, tint = Gold, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(16.dp))
        Text("播放音樂就會自動顯示歌詞", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("支援 Spotify、YouTube Music、KKBOX 等任何音樂 App，或在這裡直接搜尋 YouTube / Spotify 播放。",
            color = Color(0xB3FFFFFF), textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        TextButton(onClick = onGoSearch) { Text("搜尋歌曲", color = Gold, fontSize = 16.sp) }
        if (!MediaListener.connected) TextButton(onClick = onGoSettings) { Text("開啟「讀取其他 App 播放中歌曲」權限", color = Color.White) }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }

@Composable
fun SmallBtn(text: String, onClick: () -> Unit) {
    Text(
        text, color = Color.White, fontSize = 13.sp,
        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0x26FFFFFF)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

fun sourceLabel(source: String) = when {
    source == PlaybackService.SOURCE -> "YouTube"
    source == Spotify.PKG -> "Spotify"
    source.contains("youtube") -> "YouTube Music"
    source.contains("kkbox") -> "KKBOX"
    source.isBlank() -> ""
    else -> source.substringAfterLast('.')
}
