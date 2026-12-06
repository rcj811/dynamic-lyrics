package com.rcj.dynamiclyrics

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

object Perms {
    fun overlay(c: Context) = Build.VERSION.SDK_INT < 23 || AndroidSettings.canDrawOverlays(c)
    fun listener(c: Context) = MediaListener.isEnabled(c)
    fun notify(c: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    fun battery(c: Context) = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)

    fun openOverlay(c: Context) = c.startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${c.packageName}")))
    fun openListener(c: Context) = c.startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
    @android.annotation.SuppressLint("BatteryLife")
    fun openBattery(c: Context) = c.startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${c.packageName}")))
}

@Composable
fun SettingsScreen(refresh: Int, requestNotify: () -> Unit, onCheckUpdate: () -> Unit, onLogin: () -> Unit) {
    val c = LocalContext.current
    val s by Prefs.settings.collectAsState()
    @Suppress("UNUSED_EXPRESSION") refresh // 回到畫面時重新讀取權限狀態
    var spRefresh by remember { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Header("權限")
        PermRow("讀取其他 App 播放中的歌曲", "Spotify、YouTube Music 等 App 播歌時自動顯示歌詞（通知存取）", Perms.listener(c)) { Perms.openListener(c) }
        PermRow("懸浮窗", "在任何畫面上顯示歌詞", Perms.overlay(c)) { Perms.openOverlay(c) }
        PermRow("通知", "鎖定畫面 / 通知列顯示歌詞", Perms.notify(c)) { requestNotify() }
        PermRow("不限制背景耗電", "避免關螢幕後歌詞停止更新", Perms.battery(c)) { Perms.openBattery(c) }

        Header("顯示位置")
        Toggle("懸浮窗歌詞", "點一下出現控制列，可上下拖曳", s.overlay) { v -> Prefs.update { it.copy(overlay = v) } }
        if (s.overlayLocked) Toggle("懸浮窗鎖定（可點穿）", "關閉即可再次拖曳與操作", true) { v -> Prefs.update { it.copy(overlayLocked = v) } }
        Toggle("懸浮窗顯示翻譯", null, s.overlayLines >= 2) { v -> Prefs.update { it.copy(overlayLines = if (v) 2 else 1) } }
        SliderRow("懸浮窗字體 ${s.overlayFont}", s.overlayFont, 12..40) { v -> Prefs.update { it.copy(overlayFont = v) } }
        Toggle("鎖定畫面 / 通知列歌詞", "鎖定畫面直接看到目前這句歌詞", s.notification) { v -> Prefs.update { it.copy(notification = v) } }
        Toggle("點亮螢幕就顯示全螢幕歌詞", "播放中按電源鍵亮螢幕，直接在鎖定畫面上顯示大字歌詞（需要懸浮窗權限）", s.wakeShow) { v -> Prefs.update { it.copy(wakeShow = v) } }
        Text("桌面小工具：長按桌面 → 小工具 → 找「雲朵詞」拖到桌面。", color = Color(0xB3FFFFFF), fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))

        Header("歌詞")
        Toggle("顯示中文翻譯", "外文歌先用網易雲 / QQ 音樂的人工翻譯，沒有才用 Google 翻譯", s.translation) { v -> Prefs.update { it.copy(translation = v) } }
        SliderRow("全螢幕歌詞字體 ${s.lyricFont}", s.lyricFont, 16..44) { v -> Prefs.update { it.copy(lyricFont = v) } }

        Header("Spotify")
        @Suppress("UNUSED_EXPRESSION") spRefresh
        SpotifySection(onLogin) { spRefresh++ }

        Header("關於")
        Text("雲朵詞 ${Updater.currentVersion(c)}", color = Color.White)
        val us by Updater.state.collectAsState()
        Text(
            when (val x = us) {
                is Updater.State.Checking -> "檢查更新中…"
                is Updater.State.UpToDate -> "已是最新版"
                is Updater.State.Available -> "發現新版 ${x.r.version}"
                is Updater.State.Downloading -> "下載 ${x.r.version} 中 ${x.percent}%"
                is Updater.State.Ready -> "${x.r.version} 已下載，停止播歌後自動更新"
                is Updater.State.Installing -> "安裝 ${x.r.version} 中…"
                is Updater.State.Failed -> x.message
                else -> ""
            },
            color = Gold, fontSize = 13.sp,
        )
        Toggle("自動線上更新", "背景自動檢查並下載新版，沒在播歌時自動安裝（第一次需確認一次）", s.autoUpdate) { v -> Prefs.update { it.copy(autoUpdate = v) } }
        Text("歌詞來源：網易雲音樂、QQ 音樂、LRCLIB；簡繁轉換字典：zhconv（GPLv2）", color = Color(0x99FFFFFF), fontSize = 12.sp)
        OutlinedButton(onClick = onCheckUpdate, modifier = Modifier.padding(top = 8.dp)) { Text(if (us is Updater.State.Ready) "立即更新" else "檢查更新", color = Gold) }
        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun SpotifySection(onLogin: () -> Unit, changed: () -> Unit) {
    val c = LocalContext.current
    var id by remember { mutableStateOf(Spotify.clientId) }
    val logged = Spotify.loggedIn
    if (logged) {
        Text("✅ 已登入 Spotify", color = Color.White)
        OutlinedButton(onClick = { Spotify.logout(); changed() }, modifier = Modifier.padding(top = 6.dp)) { Text("登出", color = Color.White) }
        return
    }
    Text(
        "第一次使用要申請一組免費的 Client ID（約 3 分鐘）：\n" +
            "1. 用電腦或手機開 developer.spotify.com/dashboard，用你的 Spotify 帳號登入\n" +
            "2. 按「Create app」，名稱隨便填（例：My Lyrics）\n" +
            "3. Redirect URI 填：${Spotify.REDIRECT}（按下方按鈕複製）\n" +
            "4. 勾選「Web API」，同意條款後儲存\n" +
            "5. 進入 App 的 Settings，複製「Client ID」貼到下面，按登入",
        color = Color(0xCCFFFFFF), fontSize = 13.sp, lineHeight = 19.sp,
    )
    OutlinedButton(onClick = {
        c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("redirect", Spotify.REDIRECT))
    }, modifier = Modifier.padding(vertical = 6.dp)) { Text("複製 Redirect URI", color = Gold) }
    OutlinedTextField(id, { id = it.trim() }, label = { Text("Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Button(
        onClick = { Prefs.setStr("sp_client", id); onLogin() },
        enabled = id.length >= 20,
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1DB954)),
        modifier = Modifier.padding(top = 8.dp),
    ) { Text("登入 Spotify") }
}

@Composable
private fun Header(t: String) {
    Text(t, color = Gold, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp))
}

@Composable
private fun PermRow(title: String, desc: String, ok: Boolean, onFix: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x14FFFFFF)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text((if (ok) "✅ " else "⚠️ ") + title, color = Color.White, fontSize = 15.sp)
            Text(desc, color = Color(0x99FFFFFF), fontSize = 12.sp)
        }
        if (!ok) Button(onClick = onFix, colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.Black)) { Text("開啟") }
    }
}

@Composable
private fun Toggle(title: String, desc: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 15.sp)
            if (desc != null) Text(desc, color = Color(0x99FFFFFF), fontSize = 12.sp)
        }
        Switch(value, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Gold, checkedThumbColor = Color.Black))
    }
}

@Composable
private fun SliderRow(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Text(label, color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
    Slider(
        value = value.toFloat(), onValueChange = { onChange(it.toInt()) },
        valueRange = range.first.toFloat()..range.last.toFloat(),
        colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold),
    )
}
