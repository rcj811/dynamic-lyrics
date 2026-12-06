package com.rcj.dynamiclyrics

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity(), PlayActions {

    companion object {
        const val EXTRA_LOCK = "lock"
    }

    private var tab by mutableIntStateOf(0)
    private var lockMode by mutableStateOf(false)
    private var resumeCount by mutableIntStateOf(0)
    /** 使用者按「稍後」的版本，這次開啟不再跳出 */
    private var dismissedBuild by mutableIntStateOf(-1)
    private var crash by mutableStateOf<String?>(null)
    private var onboarding by mutableStateOf(false)

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller: MediaController?
        get() = controllerFuture?.takeIf { it.isDone }?.let { try { it.get() } catch (_: Exception) { null } }

    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { resumeCount++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyLockMode(intent)

        App.crashFile(this).takeIf { it.exists() }?.let { f -> crash = f.readText(); f.delete() }
        if (!getSharedPreferences("app", MODE_PRIVATE).getBoolean("onboarded", false)) onboarding = true

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Gold, background = Color(0xFF0B0A12), surface = Color(0xFF17151F))) {
                Root()
            }
        }
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
    }

    override fun onStop() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumeCount++
        Displays.appVisible = tab == 0
    }

    override fun onPause() {
        Displays.appVisible = false
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLockMode(intent)
        handleIntent(intent)
    }

    private fun applyLockMode(i: Intent?) {
        val lock = i?.getBooleanExtra(EXTRA_LOCK, false) == true
        lockMode = lock
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(lock)
        if (lock) tab = 0
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val data = i.data
        if (i.action == Intent.ACTION_VIEW && data?.scheme == "dynamiclyrics") {
            lifecycleScope.launch {
                val err = withContext(Dispatchers.IO) { Spotify.handleCallback(data) }
                toast(err ?: "Spotify 登入成功！")
                tab = 1; SearchMemory.source = "sp"; resumeCount++
            }
            i.data = null
            return
        }
        if (i.action == Intent.ACTION_SEND) {
            val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val id = YouTube.videoId(text) ?: run { toast("不是 YouTube 網址"); return }
            i.action = null
            lifecycleScope.launch {
                try {
                    val r = withContext(Dispatchers.IO) { YouTube.info(id) }
                    waitController()
                    playYouTube(listOf(r), 0)
                } catch (e: Exception) {
                    android.util.Log.w(LyricsEngine.TAG, "分享網址播放失敗 $id", e)
                    toast("無法讀取影片：${e.message}")
                }
            }
        }
    }

    private suspend fun waitController(): MediaController? {
        repeat(50) {
            controller?.let { return it }
            delay(100)
        }
        return controller
    }

    // ---------------- 播放 ----------------

    override fun playYouTube(list: List<YouTube.Result>, index: Int) {
        lifecycleScope.launch {
            val c = waitController() ?: run { toast("播放器尚未就緒"); return@launch }
            val items = list.drop(index).take(100).map { YouTube.mediaItem(it) }
            c.setMediaItems(items, 0, 0L)
            c.repeatMode = Player.REPEAT_MODE_OFF
            c.prepare()
            c.play()
            tab = 0
            Displays.appVisible = true
        }
    }

    override fun addYouTube(r: YouTube.Result) {
        lifecycleScope.launch {
            val c = waitController() ?: return@launch
            c.addMediaItem(YouTube.mediaItem(r))
            if (c.mediaItemCount == 1) { c.prepare(); c.play() }
            toast("已加入播放清單")
        }
    }

    override fun playSpotify(list: List<Spotify.SpTrack>, index: Int, done: (String?) -> Unit) {
        controller?.pause()
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                try { Spotify.play(applicationContext, list, index); null } catch (e: Exception) { e.message ?: "播放失敗" }
            }
            done(err)
            if (err == null) {
                tab = 0
                // Spotify 可能被叫到前景，切回歌詞畫面
                delay(600)
                startActivity(Intent(this@MainActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        }
    }

    override fun queueSpotify(t: Spotify.SpTrack, done: (String?) -> Unit) {
        lifecycleScope.launch {
            done(withContext(Dispatchers.IO) { try { Spotify.queue(t); null } catch (e: Exception) { e.message } })
        }
    }

    override fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun requestNotify() {
        if (Build.VERSION.SDK_INT >= 33) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // ---------------- 畫面 ----------------

    @Composable
    private fun Root() {
        LaunchedEffect(tab) { Displays.appVisible = tab == 0 }
        if (lockMode) {
            Box(Modifier.fillMaxSize().systemBarsPadding()) {
                LyricsScreen(lockMode = true, onGoSearch = {}, onGoSettings = {})
                TextButton(onClick = { lockMode = false; finish() }, modifier = Modifier.padding(4.dp)) { Text("✕", color = Color.White, fontSize = 20.sp) }
            }
            return
        }
        Scaffold(
            containerColor = Color(0xFF0B0A12),
            bottomBar = {
                NavigationBar(containerColor = Color(0xFF14121C)) {
                    listOf(Triple("歌詞", R.drawable.ic_lyrics, 0), Triple("搜尋", R.drawable.ic_search, 1), Triple("設定", R.drawable.ic_settings, 2)).forEach { (label, icon, i) ->
                        NavigationBarItem(
                            selected = tab == i, onClick = { tab = i },
                            icon = { Icon(painterResource(icon), label) }, label = { Text(label) },
                            colors = NavigationBarItemDefaults.colors(selectedIconColor = Color.Black, indicatorColor = Gold, unselectedIconColor = Color.White, unselectedTextColor = Color.White, selectedTextColor = Gold),
                        )
                    }
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when (tab) {
                    0 -> LyricsScreen(false, onGoSearch = { tab = 1 }, onGoSettings = { tab = 2 })
                    1 -> SearchScreen(this@MainActivity, onGoSettings = { tab = 2 })
                    else -> SettingsScreen(resumeCount, ::requestNotify, onCheckUpdate = ::manualUpdate, onLogin = {
                        try { startActivity(Spotify.loginIntent()) } catch (e: Exception) { toast("無法開啟瀏覽器") }
                    })
                }
            }
        }
        Dialogs()
    }

    private fun manualUpdate() {
        dismissedBuild = -1
        if (Updater.state.value is Updater.State.Ready && !Updater.ensureInstallPermission(this)) {
            toast("請允許「安裝未知應用程式」，回來後再按一次")
            return
        }
        Updater.installNow()
    }

    @Composable
    private fun Dialogs() {
        crash?.let { text ->
            AlertDialog(
                onDismissRequest = { crash = null },
                confirmButton = { TextButton(onClick = { crash = null }) { Text("知道了") } },
                title = { Text("上次 App 意外關閉") },
                text = { Text(text.take(1500), fontSize = 11.sp, modifier = Modifier.verticalScroll(rememberScrollState())) },
            )
        }
        val us by Updater.state.collectAsState()
        val ur = when (val x = us) {
            is Updater.State.Available -> x.r
            is Updater.State.Downloading -> x.r
            is Updater.State.Ready -> x.r
            is Updater.State.Installing -> x.r
            is Updater.State.Failed -> x.r
            else -> null
        }
        val showUpdate = ur != null && ur.build != dismissedBuild && crash == null
        if (showUpdate && ur != null) {
            AlertDialog(
                onDismissRequest = { dismissedBuild = ur.build },
                confirmButton = {
                    when (us) {
                        is Updater.State.Ready, is Updater.State.Failed -> TextButton(onClick = { manualUpdate() }) { Text(if (us is Updater.State.Failed) "重試" else "立即更新") }
                        else -> {}
                    }
                },
                dismissButton = { TextButton(onClick = { dismissedBuild = ur.build }) { Text("稍後") } },
                title = { Text("新版本 ${ur.version}") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        when (val x = us) {
                            is Updater.State.Available -> Text("準備下載…")
                            is Updater.State.Downloading -> {
                                Text("下載中 ${x.percent}%")
                                LinearProgressIndicator(progress = { x.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                            }
                            is Updater.State.Ready -> Text(
                                if (NowPlaying.state.value.playing) "已下載完成。正在播歌，暫停或停止播放後會自動更新；也可以現在更新。"
                                else "已下載完成，即將自動更新。"
                            )
                            is Updater.State.Installing -> Text("安裝中…（第一次更新需要在系統畫面按「更新」，之後就會自動完成）")
                            is Updater.State.Failed -> Text(x.message, color = Color(0xFFFF8A80))
                            else -> {}
                        }
                        if (ur.notes.isNotBlank()) Text("\n" + ur.notes, fontSize = 13.sp)
                    }
                },
            )
        }
        if (onboarding && crash == null && !showUpdate) {
            fun done() {
                onboarding = false
                getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("onboarded", true).apply()
            }
            AlertDialog(
                onDismissRequest = { done() },
                confirmButton = {
                    TextButton(onClick = { done(); requestNotify(); tab = 2 }) { Text("前往設定") }
                },
                title = { Text("歡迎使用雲朵詞") },
                text = {
                    Column {
                        Text("要讓 Spotify 等 App 播歌時自動顯示歌詞，請在設定頁開啟這幾個權限：")
                        Text("\n• 讀取其他 App 播放中的歌曲（通知存取）\n• 懸浮窗\n• 通知（鎖定畫面歌詞）\n• 不限制背景耗電")
                    }
                },
            )
        }
    }
}
