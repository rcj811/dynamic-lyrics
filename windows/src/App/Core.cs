using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Threading;
using System.Threading.Tasks;
using CloudLyrics.Core;

namespace CloudLyrics.App;

public static class Paths
{
    public static string Root { get; set; } = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "CloudLyrics");
    public static string Ensure(string sub) { var p = Path.Combine(Root, sub); Directory.CreateDirectory(p); return p; }
    public static string Log => Path.Combine(Root, "app.log");
}

public static class Log
{
    static readonly object L = new();
    public static void I(string msg)
    {
        try
        {
            Directory.CreateDirectory(Paths.Root);
            lock (L) File.AppendAllText(Paths.Log, $"{DateTime.Now:MM-dd HH:mm:ss} {msg}\n", Encoding.UTF8);
            Debug.WriteLine(msg);
        }
        catch { }
    }
}

/// <summary>所有設定（存在 %LOCALAPPDATA%\CloudLyrics\settings.json）。</summary>
public sealed class Settings
{
    // 浮動歌詞
    public bool FloatEnabled { get; set; } = true;
    public bool FloatLocked { get; set; } = false;
    public bool FloatTranslation { get; set; } = true;
    public string FontFamily { get; set; } = "Microsoft JhengHei UI";   // 舊版設定（只用來轉移）
    public string EnglishFont { get; set; } = "Calibri";
    public string ChineseFont { get; set; } = "";
    public double FontSize { get; set; } = 34;
    public string BaseColor { get; set; } = "#FFFFFFFF";
    public string HighlightColor { get; set; } = "#FFFFD54F";
    public string TranslationColor { get; set; } = "#E6FFFFFF";
    public bool Shadow { get; set; } = true;               // 沒開文字邊框時才使用
    public bool Outline { get; set; } = true;              // 文字邊框
    public string OutlineColor { get; set; } = "#FF000000";
    public double OutlineWidth { get; set; } = 3;
    public string PanelColor { get; set; } = "#FF100E18";  // 半透明背景的顏色
    public int SettingsVersion { get; set; } = 0;
    public double BackgroundOpacity { get; set; } = 0.45;  // 半透明背景濃度 0~1
    public double FloatWidth { get; set; } = 900;
    public double FloatLeft { get; set; } = double.NaN;
    public double FloatTop { get; set; } = double.NaN;
    public bool HideWhenPaused { get; set; } = true;
    public bool ToolbarOnTop { get; set; } = false;      // 工具列在歌詞上方
    public bool ShowUnlockBadge { get; set; } = true;    // 鎖定時在歌詞旁顯示解鎖小圖示

    // 歌詞
    public bool Translation { get; set; } = true;
    public double MainFontSize { get; set; } = 22;

    // 其他
    public bool AutoUpdate { get; set; } = true;
    // 要顯示哪些來源的歌詞
    public bool SourceSpotify { get; set; } = true;
    public bool SourceYouTube { get; set; } = true;     // 瀏覽器（YouTube）與 YouTube Music
    public bool SourceOthers { get; set; } = true;      // KKBOX、Apple Music 等其他播放器
    public bool StartWithWindows { get; set; } = false;
    public string SpotifyClientId { get; set; } = "";
    public string SpotifyRefresh { get; set; } = "";
    public Dictionary<string, long> Offsets { get; set; } = new();

    static string FilePath => Path.Combine(Paths.Root, "settings.json");
    static readonly JsonSerializerOptions Opt = new() { WriteIndented = true };

    public static Settings Current { get; private set; } = new();
    public static event Action? Changed;

    public static void Load()
    {
        try { if (File.Exists(FilePath)) Current = JsonSerializer.Deserialize<Settings>(File.ReadAllText(FilePath)) ?? new(); }
        catch { Current = new(); }
        if (string.IsNullOrWhiteSpace(Current.ChineseFont)) Current.ChineseFont = string.IsNullOrWhiteSpace(Current.FontFamily) ? "Microsoft JhengHei UI" : Current.FontFamily;
        if (string.IsNullOrWhiteSpace(Current.EnglishFont)) Current.EnglishFont = "Calibri";
        // v2：預設改成半透明背景（舊設定若還是完全透明就改成 45%）
        if (Current.SettingsVersion < 2)
        {
            if (Current.BackgroundOpacity <= 0.001) Current.BackgroundOpacity = 0.45;
            Current.SettingsVersion = 2;
        }
    }

    public static void Save(bool notify = true)
    {
        try { Directory.CreateDirectory(Paths.Root); File.WriteAllText(FilePath, JsonSerializer.Serialize(Current, Opt)); } catch { }
        if (notify) Changed?.Invoke();
    }

    public static void Update(Action<Settings> f, bool notify = true) { f(Current); Save(notify); }
}

// ---------------------------------------------------------------- 播放狀態

public sealed record Track(string Title, string Artist, string Album, long DurationMs, string Source)
{
    public string Key => $"{Title.Trim().ToLowerInvariant()}|{Artist.Trim().ToLowerInvariant()}";
}

public interface ITransport
{
    void PlayPause();
    void Next();
    void Prev();
    void SeekTo(long ms);
}

public sealed record PlayState(Track? Track, bool Playing, long PosMs, DateTime At, double Rate, string SourceApp)
{
    public static readonly PlayState Empty = new(null, false, 0, DateTime.UtcNow, 1, "");
    public long PositionNow() => Playing ? PosMs + (long)((DateTime.UtcNow - At).TotalMilliseconds * Rate) : PosMs;
}

public static class NowPlaying
{
    public static PlayState State { get; private set; } = PlayState.Empty;
    public static ITransport? Transport { get; private set; }
    public static event Action? TrackChanged;

    public static void Report(PlayState s, ITransport? t)
    {
        var oldKey = State.Track?.Key;
        State = s;
        Transport = t;
        if (oldKey != s.Track?.Key) TrackChanged?.Invoke();
    }

    public static long Position()
    {
        var s = State;
        if (s.Track == null) return 0;
        return s.PositionNow() + Settings.Current.Offsets.GetValueOrDefault(s.Track.Key);
    }
}

// ---------------------------------------------------------------- 歌詞引擎

public enum LyricsStatus { Idle, Loading, Found, NotFound }

public static class LyricsEngine
{
    public static LyricsStatus Status { get; private set; } = LyricsStatus.Idle;
    public static Track? Track { get; private set; }
    public static Lyrics? Lyrics { get; private set; }
    public static event Action? Changed;

    static ZhConverter? zh;
    public static ZhConverter Zh => zh ??= ZhConverter.LoadEmbedded();
    static LyricsFinder? finder;
    public static LyricsFinder Finder => finder ??= new LyricsFinder(zh: Zh, log: s => Log.I(s));
    static CancellationTokenSource? cts;

    public static void Init()
    {
        NowPlaying.TrackChanged += () => Load(NowPlaying.State.Track);
    }

    static void Set(LyricsStatus s, Track? t, Lyrics? l) { Status = s; Track = t; Lyrics = l; Changed?.Invoke(); }

    public static void Load(Track? t, bool force = false)
    {
        cts?.Cancel();
        if (t == null) { Set(LyricsStatus.Idle, null, null); return; }
        var my = cts = new CancellationTokenSource();
        Set(LyricsStatus.Loading, t, null);
        Task.Run(async () =>
        {
            var cached = force ? null : ReadCache(t);
            if (cached != null) { if (!my.IsCancellationRequested) Set(LyricsStatus.Found, t, cached); return; }
            var track = t;
            if (track.DurationMs <= 0)
            {
                await Task.Delay(1500);
                var now = NowPlaying.State.Track;
                if (now != null && now.Key == t.Key) track = now;
            }
            Lyrics? res = null;
            try { res = Finder.Find(track.Title, track.Artist, track.DurationMs); }
            catch (Exception e) { Log.I("找歌詞失敗：" + e.Message); }
            if (my.IsCancellationRequested) return;
            if (res != null)
            {
                WriteCache(t, res);
                Log.I($"歌詞來源 {res.Source}，{res.Lines.Count} 行，同步={res.Synced}，翻譯={res.TranslationSource}");
                Set(LyricsStatus.Found, t, res);
            }
            else Set(LyricsStatus.NotFound, t, null);
        });
    }

    public static void Reload() => Load(NowPlaying.State.Track, true);

    /// <summary>自我測試用：直接放入假歌詞。</summary>
    public static void SetForTest(Track t, Lyrics l) { cts?.Cancel(); Set(LyricsStatus.Found, t, l); }

    public static Task<List<Preview>> PreviewsAsync(string title, string artist, long dur) =>
        Task.Run(() => { try { return Finder.PreviewAll(title, artist, dur).Where(p => p.Lyrics != null).ToList(); } catch { return new List<Preview>(); } });

    public static async Task<bool> ChooseAsync(Track t, Preview p, List<Preview> all)
    {
        if (p.Lyrics == null) return false;
        var l = await Task.Run(() => Finder.Finish(p.Lyrics, all.Where(x => !ReferenceEquals(x, p) && x.Lyrics != null).Select(x => x.Lyrics!).ToList()));
        WriteCache(t, l);
        Log.I($"手動選擇歌詞：{p.S.C.Source}「{p.S.C.Title}」");
        if (NowPlaying.State.Track?.Key == t.Key) Set(LyricsStatus.Found, t, l);
        return true;
    }

    // ---------------- 快取 ----------------

    static string FileFor(Track t)
    {
        var h = Convert.ToHexString(MD5.HashData(Encoding.UTF8.GetBytes(t.Key))).ToLowerInvariant();
        return Path.Combine(Paths.Ensure("lyrics"), h + ".json");
    }

    static Lyrics? ReadCache(Track t)
    {
        try
        {
            var f = FileFor(t);
            if (!File.Exists(f)) return null;
            var o = JsonNode.Parse(File.ReadAllText(f))!;
            var lines = ((JsonArray)o["lines"]!).Select(x => new LyricLine((long)x!["t"]!, (string)x["s"]!, ((string?)x["tr"]) is { Length: > 0 } tr ? tr : null)).ToList();
            return new Lyrics(lines, (bool)o["synced"]!, (string)o["src"]!, ((string?)o["tsrc"]) is { Length: > 0 } ts ? ts : null);
        }
        catch { return null; }
    }

    static void WriteCache(Track t, Lyrics l)
    {
        try
        {
            var arr = new JsonArray(l.Lines.Select(x => (JsonNode)new JsonObject { ["t"] = x.TimeMs, ["s"] = x.Text, ["tr"] = x.Translation ?? "" }).ToArray());
            var o = new JsonObject { ["lines"] = arr, ["synced"] = l.Synced, ["src"] = l.Source, ["tsrc"] = l.TranslationSource ?? "", ["title"] = t.Title, ["artist"] = t.Artist };
            File.WriteAllText(FileFor(t), o.ToJsonString());
        }
        catch { }
    }

    /// <summary>目前這句的資訊（浮動歌詞、主視窗共用）。</summary>
    public static LineInfo Info()
    {
        var ps = NowPlaying.State;
        var t = ps.Track;
        string status = Status switch { LyricsStatus.Loading => "正在尋找歌詞…", LyricsStatus.NotFound => "找不到歌詞", _ => "" };
        var l = Lyrics;
        if (t == null || l == null || Track?.Key != t.Key || l.Lines.Count == 0)
            return new LineInfo(t, -1, t?.Title ?? "", status.Length > 0 ? status : t?.Artist, "", 0, ps.Playing);
        if (!l.Synced) return new LineInfo(t, -1, t.Title, "（此歌詞沒有時間軸）", "", 0, ps.Playing);
        var pos = NowPlaying.Position();
        var i = Lrc.IndexAt(l.Lines, pos);
        if (i < 0) return new LineInfo(t, -1, t.Title, t.Artist, l.Lines[0].Text, 0, ps.Playing);
        var line = l.Lines[i];
        return new LineInfo(t, i, string.IsNullOrWhiteSpace(line.Text) ? "♪" : line.Text, line.Translation,
            i + 1 < l.Lines.Count ? l.Lines[i + 1].Text : "", Lrc.Progress(l.Lines, i, pos, t.DurationMs), ps.Playing);
    }
}

public sealed record LineInfo(Track? Track, int Index, string Current, string? Sub, string Next, double Progress, bool Playing);
