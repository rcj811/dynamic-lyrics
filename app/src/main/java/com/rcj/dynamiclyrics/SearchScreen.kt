package com.rcj.dynamiclyrics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 搜尋後要做的事（由 MainActivity 實作）。 */
interface PlayActions {
    fun playYouTube(list: List<YouTube.Result>, index: Int)
    fun addYouTube(r: YouTube.Result)
    fun playSpotify(list: List<Spotify.SpTrack>, index: Int, done: (String?) -> Unit)
    fun queueSpotify(t: Spotify.SpTrack, done: (String?) -> Unit)
    fun toast(msg: String)
}

/** 搜尋狀態留在記憶體，切換分頁不會消失。 */
object SearchMemory {
    var source by mutableStateOf("yt")
    var query by mutableStateOf("")
    var kind by mutableStateOf(YouTube.Kind.SONGS)
    var ytPage: YouTube.SearchPage? = null
    var yt by mutableStateOf<List<YouTube.Result>>(emptyList())
    var sp by mutableStateOf<List<Spotify.SpTrack>>(emptyList())
}

@Composable
fun SearchScreen(actions: PlayActions, onGoSettings: () -> Unit) {
    val m = SearchMemory
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val spReady = Spotify.loggedIn

    fun search() {
        val q = m.query.trim()
        if (q.isEmpty()) return
        focus.clearFocus()
        busy = true; error = ""
        scope.launch {
            try {
                if (m.source == "yt") {
                    val page = withContext(Dispatchers.IO) { YouTube.search(q, m.kind) }
                    m.ytPage = page; m.yt = page.results
                    if (page.results.isEmpty()) error = "沒有結果"
                } else {
                    m.sp = withContext(Dispatchers.IO) { Spotify.search(q) }
                    if (m.sp.isEmpty()) error = "沒有結果"
                }
            } catch (e: Exception) {
                error = "搜尋失敗：${e.message ?: e.javaClass.simpleName}"
            }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SourceChip("YouTube", m.source == "yt") { m.source = "yt"; error = "" }
            SourceChip("Spotify", m.source == "sp") { m.source = "sp"; error = "" }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                m.query, { m.query = it }, modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                placeholder = { Text(if (m.source == "yt") "搜尋 YouTube 歌曲、歌手" else "搜尋 Spotify 歌曲、歌手") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
            )
            IconButton(onClick = { search() }) { Icon(painterResource(R.drawable.ic_search), "搜尋", tint = Gold) }
        }
        if (m.source == "yt") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                YouTube.Kind.entries.forEach { k -> SourceChip(k.label, m.kind == k) { m.kind = k; search() } }
            }
        }
        if (busy) Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator(color = Gold) }
        if (error.isNotEmpty()) Text(error, color = Color(0xFFFF8A80), modifier = Modifier.padding(8.dp))

        if (m.source == "sp" && !spReady) {
            SpotifySetupHint(onGoSettings)
            return@Column
        }

        val list = rememberLazyListState()
        if (m.source == "yt") {
            LaunchedEffect(list) {
                snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
                    val page = m.ytPage
                    if (!busy && page?.next != null && last >= m.yt.size - 3) {
                        busy = true
                        try {
                            val more = withContext(Dispatchers.IO) { YouTube.searchMore(page) }
                            m.ytPage = more; m.yt = m.yt + more.results
                        } catch (_: Exception) {}
                        busy = false
                    }
                }
            }
            LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(m.yt, key = { i, r -> "$i${r.id}" }) { i, r ->
                    ResultRow(r.thumb, r.title, listOf(r.artist.removeSuffix(" - Topic"), dur(r.durationSec * 1000)).filter { it.isNotBlank() }.joinToString(" · "),
                        onClick = { actions.playYouTube(m.yt, i) }, onAdd = { actions.addYouTube(r) })
                }
            }
        } else {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(m.sp, key = { i, t -> "$i${t.id}" }) { i, t ->
                    ResultRow(t.image, t.title, "${t.artist} · ${dur(t.durationMs)}",
                        onClick = {
                            busy = true
                            actions.playSpotify(m.sp, i) { err -> busy = false; if (err != null) error = err }
                        },
                        onAdd = { actions.queueSpotify(t) { err -> actions.toast(err ?: "已加入 Spotify 待播清單") } })
                }
            }
        }
    }
}

@Composable
private fun SpotifySetupHint(onGoSettings: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("尚未登入 Spotify", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("登入後就能在這裡搜尋並用手機上的 Spotify 播放（需要 Premium）。\n只想看歌詞的話不用登入，直接在 Spotify 播歌即可。",
            color = Color(0xB3FFFFFF), fontSize = 14.sp)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onGoSettings, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1DB954))) { Text("到設定登入 Spotify") }
    }
}

@Composable
private fun SourceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Gold, selectedLabelColor = Color.Black, labelColor = Color.White),
    )
}

@Composable
private fun ResultRow(thumb: String?, title: String, sub: String, onClick: () -> Unit, onAdd: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x22FFFFFF)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            Text(sub, color = Color(0x99FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
        }
        TextButton(onClick = onAdd) { Text("＋", color = Gold, fontSize = 22.sp) }
    }
}

fun dur(ms: Long): String {
    if (ms <= 0) return ""
    val s = ms / 1000
    return "${s / 60}:${"%02d".format(s % 60)}"
}
