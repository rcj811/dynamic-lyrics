package com.rcj.dynamiclyrics

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 線上更新：
 * - 開 App 時與每 6 小時在背景檢查 GitHub Releases
 * - 有新版自動下載（App 內顯示進度）
 * - 沒在播歌時自動安裝；第一次需要按一次「更新」確認，之後系統允許 App 自己靜默更新
 */
object Updater {
    private const val REPO = "rcj811/dynamic-lyrics"
    private const val APK_NAME = "dynamic-lyrics.apk"
    private const val TAG = "DL-Update"
    private const val CHANNEL = "update"
    private const val NOTIF_ID = 31
    private const val CHECK_EVERY_MS = 6L * 60 * 60 * 1000

    data class Release(val build: Int, val apkUrl: String, val notes: String) {
        val version get() = versionOf(build.toLong())
    }

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class Available(val r: Release) : State
        data class Downloading(val r: Release, val percent: Int) : State
        data class Ready(val r: Release, val file: File) : State
        data class Installing(val r: Release) : State
        data class Failed(val r: Release?, val message: String) : State
        data object UpToDate : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loop: Job? = null
    private var downloadJob: Job? = null
    private lateinit var app: Context

    fun versionOf(build: Long) = "v1.0.$build"
    fun currentVersion(context: Context) = versionOf(currentBuild(context))

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).followRedirects(true).build()
    }

    fun currentBuild(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    private fun buildOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()

    // ---------------- 自動流程 ----------------

    /** App 啟動時呼叫一次：立即檢查，之後每 6 小時檢查。 */
    fun start(context: Context) {
        if (loop != null) return
        app = context.applicationContext
        createChannel()
        cleanupOld()
        app.getSharedPreferences("app", Context.MODE_PRIVATE).let { sp ->
            if (sp.getLong("lastBuild", 0) == 0L) sp.edit().putLong("lastBuild", currentBuild(app)).apply()
        }
        loop = scope.launch {
            while (isActive) {
                if (Prefs.settings.value.autoUpdate) checkAndDownload(auto = true)
                delay(CHECK_EVERY_MS)
            }
        }
        // 下載好了就等「沒在播歌」時安裝
        scope.launch {
            while (isActive) {
                val s = _state.value
                if (s is State.Ready && Prefs.settings.value.autoUpdate && !pauseAutoInstall && !NowPlaying.state.value.playing) {
                    delay(3000)
                    val again = _state.value
                    if (again is State.Ready && !pauseAutoInstall && !NowPlaying.state.value.playing) install(again.r, again.file)
                }
                delay(5000)
            }
        }
    }

    /** 手動「檢查更新」或自動檢查。 */
    fun checkAndDownload(auto: Boolean = false) {
        val s = _state.value
        if (s is State.Downloading || s is State.Installing || s is State.Checking) return
        if (s is State.Ready) { if (!auto) install(s.r, s.file); return }
        _state.value = State.Checking
        scope.launch {
            val r = withContext(Dispatchers.IO) { checkNewer(app) }
            if (r == null) {
                _state.value = State.UpToDate
                return@launch
            }
            Log.i(TAG, "發現新版 ${r.version}")
            _state.value = State.Available(r)
            download(r)
        }
    }

    // ---------------- 檢查 ----------------

    /** 在背景執行緒呼叫。沒有新版或失敗回傳 null。 */
    fun checkNewer(context: Context): Release? = try {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val json = JSONObject(resp.body?.string() ?: return null)
            val build = json.optString("tag_name").removePrefix("build-").toIntOrNull() ?: return null
            if (build <= currentBuild(context)) return null
            val assets = json.optJSONArray("assets") ?: return null
            var url: String? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name") == APK_NAME) url = a.optString("browser_download_url")
            }
            val notes = json.optString("body").lines()
                .filterNot { it.startsWith("## ") }
                .joinToString("\n") { it.removePrefix("### ") }
                .trim()
            Release(build, url ?: return null, notes)
        }
    } catch (e: Exception) {
        Log.w(TAG, "檢查更新失敗：${e.message}")
        null
    }

    // ---------------- 下載 ----------------

    private fun dir() = File(app.filesDir, "update").apply { mkdirs() }

    private fun cleanupOld() {
        try {
            val cur = currentBuild(app)
            dir().listFiles()?.forEach { f ->
                val b = f.name.removePrefix("dl-").removeSuffix(".apk").removeSuffix(".part").toLongOrNull()
                if (b == null || b <= cur) f.delete()
            }
        } catch (_: Exception) {}
    }

    private fun download(r: Release) {
        downloadJob?.cancel()
        downloadJob = scope.launch {
            _state.value = State.Downloading(r, 0)
            val result = withContext(Dispatchers.IO) {
                try {
                    val target = File(dir(), "dl-${r.build}.apk")
                    if (target.exists() && verify(target, r)) return@withContext target
                    val part = File(dir(), "dl-${r.build}.part")
                    client.newCall(Request.Builder().url(r.apkUrl).build()).execute().use { resp ->
                        if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
                        val body = resp.body ?: throw java.io.IOException("沒有內容")
                        val total = body.contentLength()
                        var done = 0L
                        var lastPct = -1
                        body.byteStream().use { input ->
                            part.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    if (total > 0) {
                                        val pct = (done * 100 / total).toInt()
                                        if (pct != lastPct) { lastPct = pct; _state.value = State.Downloading(r, pct) }
                                    }
                                }
                            }
                        }
                    }
                    if (!verify(part, r)) { part.delete(); throw java.io.IOException("下載的檔案不完整或版本不符") }
                    part.renameTo(target)
                    target
                } catch (e: Exception) {
                    Log.w(TAG, "下載失敗", e)
                    e
                }
            }
            when (result) {
                is File -> {
                    Log.i(TAG, "新版下載完成 ${r.version}")
                    _state.value = State.Ready(r, result)
                }
                is Exception -> _state.value = State.Failed(r, "下載失敗：${result.message}")
            }
        }
    }

    /** 確認 APK 是本 App、而且是那個版本。 */
    private fun verify(f: File, r: Release): Boolean {
        val info = app.packageManager.getPackageArchiveInfo(f.path, 0) ?: return false
        return info.packageName == app.packageName && buildOf(info) == r.build.toLong()
    }

    // ---------------- 安裝 ----------------

    fun canInstall(context: Context) = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** 允許安裝未知來源 App（第一次更新時需要）。回傳 false 表示已帶使用者去設定頁。 */
    fun ensureInstallPermission(context: Context): Boolean {
        if (canInstall(context)) return true
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return false
    }

    /** 用 PackageInstaller 安裝；Android 12 以上第一次確認後，之後自動更新不用再按。 */
    fun install(r: Release, file: File) {
        if (!canInstall(app)) {
            _state.value = State.Failed(r, "請先允許「安裝未知應用程式」，再按一次更新")
            notifyUser(r, "新版 ${r.version} 已下載好", "點這裡允許安裝並完成更新")
            return
        }
        _state.value = State.Installing(r)
        scope.launch(Dispatchers.IO) {
            try {
                val pi = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(app.packageName)
                    if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    if (Build.VERSION.SDK_INT >= 26) setInstallReason(android.content.pm.PackageManager.INSTALL_REASON_USER)
                }
                val id = pi.createSession(params)
                pi.openSession(id).use { session ->
                    file.inputStream().use { input ->
                        session.openWrite("base.apk", 0, file.length()).use { out ->
                            input.copyTo(out)
                            session.fsync(out)
                        }
                    }
                    val intent = Intent(app, UpdateReceiver::class.java).setAction(UpdateReceiver.ACTION).putExtra("build", r.build)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    session.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
                }
                Log.i(TAG, "已送出安裝 ${r.version}")
            } catch (e: Exception) {
                Log.w(TAG, "安裝失敗", e)
                _state.value = State.Failed(r, "安裝失敗：${e.message}")
            }
        }
    }

    internal fun onInstallResult(status: Int, message: String?, confirm: Intent?, build: Int) {
        val r = (_state.value as? State.Installing)?.r ?: Release(build, "", "")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // 第一次更新：系統要使用者按「更新」確認
                if (confirm != null) {
                    try {
                        app.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {
                        notifyUser(r, "新版 ${r.version} 已準備好", "點這裡完成更新", confirm)
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i(TAG, "更新成功")
            else -> {
                Log.w(TAG, "安裝結果 $status：$message")
                val file = File(dir(), "dl-$build.apk")
                _state.value = if (status == PackageInstaller.STATUS_FAILURE_ABORTED && file.exists())
                    State.Ready(r, file).also { pauseAutoInstall = true }
                else State.Failed(r, "安裝沒有完成：${message ?: status}")
            }
        }
    }

    /** 使用者在系統確認畫面按取消後，不再自動跳出，改等使用者手動按更新。 */
    @Volatile private var pauseAutoInstall = false

    fun installNow() {
        pauseAutoInstall = false
        when (val s = _state.value) {
            is State.Ready -> install(s.r, s.file)
            else -> checkAndDownload(auto = false)
        }
    }

    // ---------------- 通知 ----------------

    private fun createChannel() {
        val nm = app.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "App 更新", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    private fun notifyUser(r: Release, title: String, text: String, target: Intent? = null) {
        try {
            val open = target ?: Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(app, 5, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_music)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            app.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
        } catch (_: Exception) {}
        Log.i(TAG, "通知：$title ${r.version}")
    }

    /** 更新完成後第一次啟動：清掉下載檔、告訴使用者。 */
    internal fun onUpdated(context: Context) {
        app = context.applicationContext
        createChannel()
        cleanupOld()
        // 只有版本變新才通知（降版重裝不通知）
        val sp = context.getSharedPreferences("app", Context.MODE_PRIVATE)
        val cur = currentBuild(context)
        val last = sp.getLong("lastBuild", 0)
        sp.edit().putLong("lastBuild", cur).apply()
        if (cur > last) notifyUser(Release(cur.toInt(), "", ""), "雲朵詞已更新到 ${currentVersion(context)}", "點這裡查看")
    }
}

/** 接收安裝結果與「App 已更新」通知。 */
class UpdateReceiver : BroadcastReceiver() {
    companion object { const val ACTION = "com.rcj.dynamiclyrics.INSTALL_RESULT" }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION -> {
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                Updater.onInstallResult(status, msg, confirm, intent.getIntExtra("build", 0))
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> Updater.onUpdated(context)
        }
    }
}
