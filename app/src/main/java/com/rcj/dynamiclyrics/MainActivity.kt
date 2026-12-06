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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
    private var update by mutableStateOf<Updater.Release?>(null)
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
        lifecycleScope.launch {
            update = withContext(Dispatchers.IO) { Updater.checkNewer(this@MainActivity) }
        }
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
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { Updater.checkNewer(this@MainActivity) }
            if (r == null) toast("已是最新版 ${Updater.currentVersion(this@MainActivity)}") else update = r
        }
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
        update?.let { r ->
            AlertDialog(
                onDismissRequest = { update = null },
                confirmButton = {
                    TextButton(onClick = {
                        update = null
                        if (Updater.ensureInstallPermission(this)) Updater.downloadAndInstall(this, r)
                        else toast("請允許安裝後再按一次更新")
                    }) { Text("更新") }
                },
                dismissButton = { TextButton(onClick = { update = null }) { Text("稍後") } },
                title = { Text("有新版本 ${r.version}") },
                text = { Text(r.notes.ifBlank { "修正與改進" }, modifier = Modifier.verticalScroll(rememberScrollState())) },
            )
        }
        if (onboarding && crash == null && update == null) {
            fun done() {
                onboarding = false
                getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("onboarded", true).apply()
            }
            AlertDialog(
                onDismissRequest = { done() },
                confirmButton = {
                    TextButton(onClick = { done(); requestNotify(); tab = 2 }) { Text("前往設定") }
                },
                title = { Text("歡迎使用靈動歌詞") },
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
