package com.rcj.dynamiclyrics

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * 透過「通知存取」權限讀取所有音樂 App（Spotify、YouTube Music、KKBOX…）正在播放的歌與進度。
 * 系統會一直綁著這個服務，所以 App 在背景也能持續顯示歌詞。
 */
class MediaListener : NotificationListenerService() {

    private val main = Handler(Looper.getMainLooper())
    private var msm: MediaSessionManager? = null
    private val callbacks = HashMap<MediaController, MediaController.Callback>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        val m = getSystemService(MediaSessionManager::class.java)
        msm = m
        val cn = ComponentName(this, MediaListener::class.java)
        try {
            m.addOnActiveSessionsChangedListener(sessionsListener, cn, main)
            sessionsListener.onActiveSessionsChanged(m.getActiveSessions(cn))
        } catch (_: SecurityException) {
        }
        Displays.ensureStarted(applicationContext)
    }

    override fun onListenerDisconnected() {
        connected = false
        try { msm?.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Exception) {}
        clearAll()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        connected = false
        clearAll()
        super.onDestroy()
    }

    private fun clearAll() {
        for ((c, cb) in callbacks) {
            try { c.unregisterCallback(cb) } catch (_: Exception) {}
            NowPlaying.report(c.packageName, null)
        }
        callbacks.clear()
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        val controllers = (list ?: emptyList()).filter { it.packageName != packageName }
        // 移除已消失的
        val gone = callbacks.keys.filter { old -> controllers.none { it.sessionToken == old.sessionToken } }
        for (c in gone) {
            callbacks.remove(c)?.let { try { c.unregisterCallback(it) } catch (_: Exception) {} }
            if (controllers.none { it.packageName == c.packageName }) NowPlaying.report(c.packageName, null)
        }
        // 加入新的
        for (c in controllers) {
            if (callbacks.keys.any { it.sessionToken == c.sessionToken }) continue
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = publish(c)
                override fun onMetadataChanged(metadata: MediaMetadata?) = publish(c)
                override fun onSessionDestroyed() {
                    callbacks.remove(c)
                    NowPlaying.report(c.packageName, null)
                }
            }
            c.registerCallback(cb, main)
            callbacks[c] = cb
            publish(c)
        }
    }

    private fun publish(c: MediaController) {
        val md = c.metadata
        val ps = c.playbackState
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        if (md == null || title.isNullOrBlank()) {
            NowPlaying.report(c.packageName, null)
            return
        }
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
        val art = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: md.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
        val track = Track(
            title = title, artist = artist,
            album = md.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: "",
            durationMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0),
            pkg = c.packageName, artUri = art,
        )
        val playing = ps?.state == PlaybackState.STATE_PLAYING
        val now = SystemClock.elapsedRealtime()
        val pos = ps?.position ?: 0L
        val updated = ps?.lastPositionUpdateTime?.takeIf { it > 0 } ?: now
        NowPlaying.report(
            c.packageName,
            PlayState(track, playing, pos, updated, ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f),
            ControllerTransport(c),
        )
    }

    private class ControllerTransport(private val c: MediaController) : Transport {
        override fun playPause() {
            val s = c.playbackState?.state
            if (s == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
        }
        override fun next() = c.transportControls.skipToNext()
        override fun prev() = c.transportControls.skipToPrevious()
        override fun seekTo(ms: Long) = c.transportControls.seekTo(ms)
    }

    companion object {
        @Volatile var connected = false

        fun isEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            val cn = ComponentName(context, MediaListener::class.java)
            return flat.split(":").any { ComponentName.unflattenFromString(it) == cn }
        }
    }
}
