using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Windows.Media.Control;

namespace CloudLyrics.App;

/// <summary>
/// 透過 Windows 媒體控制（系統音量旁邊那個播放資訊）讀取 Spotify、瀏覽器 YouTube、KKBOX 等正在播的歌與進度。
/// </summary>
public static class MediaWatcher
{
    static GlobalSystemMediaTransportControlsSessionManager? mgr;
    static Timer? timer;
    static readonly Dictionary<string, (string Title, string Artist, string Album)> propsCache = new();
    static string activeApp = "";
    public static string LastError { get; private set; } = "";
    public static int SessionCount { get; private set; }

    public static async Task StartAsync()
    {
        try
        {
            mgr = await GlobalSystemMediaTransportControlsSessionManager.RequestAsync();
            mgr.SessionsChanged += (_, _) => propsCache.Clear();
            timer = new Timer(_ => Poll(), null, 0, 700);
            Log.I("媒體偵測已啟動");
        }
        catch (Exception e)
        {
            LastError = e.Message;
            Log.I("媒體偵測無法啟動：" + e.Message);
        }
    }

    static int polling;

    static void Poll()
    {
        if (Interlocked.Exchange(ref polling, 1) == 1) return;
        try { PollOnce().GetAwaiter().GetResult(); }
        catch (Exception e) { LastError = e.Message; }
        finally { polling = 0; }
    }

    static async Task PollOnce()
    {
        var m = mgr;
        if (m == null) return;
        // 只看設定裡勾選的來源（Spotify / YouTube / 其他）
        var sessions = m.GetSessions().Where(x => Allowed(x.SourceAppUserModelId)).ToList();
        SessionCount = sessions.Count;
        if (sessions.Count == 0) { if (NowPlaying.State.Track != null) NowPlaying.Report(PlayState.Empty, null); return; }

        bool IsPlaying(GlobalSystemMediaTransportControlsSession s)
        {
            try { return s.GetPlaybackInfo()?.PlaybackStatus == GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing; } catch { return false; }
        }

        // 正在播放的優先；沿用上次的來源；否則用系統目前的
        var pick = sessions.FirstOrDefault(s => s.SourceAppUserModelId == activeApp && IsPlaying(s))
                   ?? sessions.FirstOrDefault(IsPlaying)
                   ?? sessions.FirstOrDefault(s => s.SourceAppUserModelId == activeApp)
                   ?? sessions[0];
        activeApp = pick.SourceAppUserModelId;

        var props = await pick.TryGetMediaPropertiesAsync();
        var title = props?.Title ?? "";
        var artist = props?.Artist ?? "";
        if (string.IsNullOrWhiteSpace(artist)) artist = props?.AlbumArtist ?? "";
        if (string.IsNullOrWhiteSpace(title)) { NowPlaying.Report(PlayState.Empty, null); return; }

        var tl = pick.GetTimelineProperties();
        var info = pick.GetPlaybackInfo();
        bool playing = info?.PlaybackStatus == GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing;
        double rate = info?.PlaybackRate ?? 1.0;
        if (rate <= 0) rate = 1.0;
        long dur = (long)(tl.EndTime - tl.StartTime).TotalMilliseconds;
        long pos = (long)(tl.Position - tl.StartTime).TotalMilliseconds;
        var at = tl.LastUpdatedTime.UtcDateTime;
        if (at.Year < 2000 || at > DateTime.UtcNow.AddSeconds(5)) at = DateTime.UtcNow;

        var track = new Track(title, artist, props?.AlbumTitle ?? "", Math.Max(0, dur), AppName(pick.SourceAppUserModelId));
        var state = new PlayState(track, playing, Math.Max(0, pos), at, rate, pick.SourceAppUserModelId);

        // 位置沒變但時間戳更新（有些 App 不更新 Position）時，用上次推算值避免跳回
        var prev = NowPlaying.State;
        if (prev.Track?.Key == track.Key && playing && prev.Playing && Math.Abs(state.PositionNow() - prev.PositionNow()) < 1500 && pos == prev.PosMs)
            state = prev with { Playing = playing, Rate = rate };

        NowPlaying.Report(state, new SessionTransport(pick));
    }

    public enum Kind { Spotify, YouTube, Other }

    static readonly string[] Browsers = { "chrome", "msedge", "edge", "firefox", "brave", "opera", "vivaldi", "arc", "whale", "iexplore" };

    /// <summary>判斷播放來源：Spotify、YouTube（瀏覽器 / YouTube Music）、其他。</summary>
    public static Kind Classify(string appId)
    {
        var s = (appId ?? "").ToLowerInvariant();
        if (s.Contains("spotify")) return Kind.Spotify;
        if (s.Contains("youtube") || Browsers.Any(b => s.Contains(b))) return Kind.YouTube;
        return Kind.Other;
    }

    public static bool Allowed(string appId)
    {
        var st = Settings.Current;
        return Classify(appId) switch
        {
            Kind.Spotify => st.SourceSpotify,
            Kind.YouTube => st.SourceYouTube,
            _ => st.SourceOthers,
        };
    }

    public static string AppName(string id)
    {
        var s = id.ToLowerInvariant();
        if (s.Contains("spotify")) return "Spotify";
        if (s.Contains("chrome")) return "Chrome";
        if (s.Contains("msedge") || s.Contains("edge")) return "Edge";
        if (s.Contains("firefox")) return "Firefox";
        if (s.Contains("kkbox")) return "KKBOX";
        if (s.Contains("youtube")) return "YouTube Music";
        var name = id.Split('!')[0].Split('\\').Last();
        return name.EndsWith(".exe", StringComparison.OrdinalIgnoreCase) ? name[..^4] : name;
    }

    sealed class SessionTransport : ITransport
    {
        readonly GlobalSystemMediaTransportControlsSession s;
        public SessionTransport(GlobalSystemMediaTransportControlsSession s) => this.s = s;
        public void PlayPause() => _ = s.TryTogglePlayPauseAsync();
        public void Next() => _ = s.TrySkipNextAsync();
        public void Prev() => _ = s.TrySkipPreviousAsync();
        public void SeekTo(long ms) => _ = s.TryChangePlaybackPositionAsync(TimeSpan.FromMilliseconds(ms).Ticks);
    }
}
