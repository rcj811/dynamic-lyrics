package com.rcj.dynamiclyrics

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** 內建 YouTube 播放器（背景、關螢幕持續播放），並回報播放進度給歌詞引擎。 */
class PlaybackService : MediaSessionService() {

    companion object {
        const val CHANNEL_ID = "playing"
        const val SOURCE = "app:youtube"
    }

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private val main = Handler(Looper.getMainLooper())
    private val retries = HashMap<String, Int>()

    override fun onCreate() {
        super.onCreate()
        setupNotification()

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(DownloaderImpl.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
        val resolving = ResolvingDataSource.Factory(DefaultDataSource.Factory(this, http)) { spec ->
            if (spec.uri.scheme == "yt") {
                val id = spec.uri.lastPathSegment ?: throw UnplayableException("網址錯誤")
                spec.withUri(android.net.Uri.parse(YouTube.streamUrl(id)))
            } else spec
        }

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(resolving))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(listener)

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player).setSessionActivity(open).setCallback(callback).build()
        Displays.ensureStarted(applicationContext)
    }

    private fun setupNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "播放中", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(ch)
        }
        val provider = DefaultMediaNotificationProvider.Builder(this).setChannelId(CHANNEL_ID).setChannelName(R.string.channel_playing).build()
        provider.setSmallIcon(R.drawable.ic_music)
        setMediaNotificationProvider(provider)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        NowPlaying.report(SOURCE, null)
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }

    // ---------------- 回報進度 ----------------

    private val transport = object : Transport {
        override fun playPause() { if (player.isPlaying) player.pause() else { if (player.playbackState == Player.STATE_IDLE) player.prepare(); player.play() } }
        override fun next() { if (player.hasNextMediaItem()) player.seekToNextMediaItem() }
        override fun prev() { player.seekToPrevious() }
        override fun seekTo(ms: Long) { player.seekTo(ms) }
    }

    private fun publish() {
        val item = player.currentMediaItem
        if (item == null) {
            NowPlaying.report(SOURCE, null)
            return
        }
        val md = item.mediaMetadata
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val track = Track(
            title = md.title?.toString() ?: "",
            artist = md.artist?.toString() ?: "",
            durationMs = dur,
            pkg = packageName,
            artUri = md.artworkUri?.toString(),
        )
        NowPlaying.report(
            SOURCE,
            PlayState(track, player.isPlaying, player.currentPosition, SystemClock.elapsedRealtime(), player.playbackParameters.speed),
            transport,
        )
    }

    private val listener = object : Player.Listener {
        override fun onEvents(p: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                )
            ) publish()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) player.currentMediaItem?.let { retries.remove(it.mediaId) }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = publish()

        override fun onPlayerError(error: PlaybackException) {
            val item = player.currentMediaItem ?: return
            val id = item.mediaId.removePrefix(YouTube.PREFIX)
            val n = retries[item.mediaId] ?: 0
            if (n < 2) {
                retries[item.mediaId] = n + 1
                YouTube.invalidate(id)
                val pos = player.currentPosition
                main.postDelayed({ player.seekTo(player.currentMediaItemIndex, pos); player.prepare(); player.play() }, 1500)
            } else if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem(); player.prepare()
            }
        }
    }

    private val callback = object : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val fixed = mediaItems.map { m ->
                val uri = m.requestMetadata.mediaUri ?: m.localConfiguration?.uri
                if (uri == null) m else m.buildUpon().setUri(uri).build()
            }.toMutableList()
            return Futures.immediateFuture(fixed)
        }
    }
}
