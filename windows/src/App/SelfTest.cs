using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using CloudLyrics.Core;

namespace CloudLyrics.App;

/// <summary>
/// 自動測試（CI 用）：CloudLyrics.exe --selftest &lt;輸出資料夾&gt;
/// 用假歌詞畫出浮動歌詞與主視窗並截圖，並測試鎖定穿透、Spotify 回傳解析、媒體偵測、線上更新檢查、真實歌詞搜尋。
/// </summary>
public static class SelfTest
{
    static readonly StringBuilder log = new();
    static int failures;
    static string outDir = "";

    static void W(string s) { log.AppendLine(s); Console.WriteLine(s); }
    static void Ok(bool ok, string what) { W((ok ? "✅ " : "❌ ") + what); if (!ok) failures++; }

    public static int Run(List<string> args)
    {
        var i = args.IndexOf("--selftest");
        outDir = i + 1 < args.Count && !args[i + 1].StartsWith("--") ? args[i + 1] : Path.Combine(Path.GetTempPath(), "cloudlyrics-selftest");
        Directory.CreateDirectory(outDir);
        Paths.Root = Path.Combine(outDir, "data");
        Directory.CreateDirectory(Paths.Root);
        W($"雲朵詞 Windows 自我測試 {Updater.CurrentVersion}  {DateTime.Now:yyyy-MM-dd HH:mm:ss}");

        var app = new System.Windows.Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        app.Startup += async (_, _) =>
        {
            try { await RunAll(app.Dispatcher); }
            catch (Exception e) { Ok(false, "測試過程發生錯誤：" + e); }
            File.WriteAllText(Path.Combine(outDir, "smoketest.log"), log.ToString(), Encoding.UTF8);
            app.Shutdown(failures == 0 ? 0 : 1);
        };
        return app.Run();
    }

    static async Task Pump(int ms) { var end = DateTime.UtcNow.AddMilliseconds(ms); while (DateTime.UtcNow < end) await Task.Delay(30); }

    static void Snap(FrameworkElement el, string name, bool desktopBg = false)
    {
        try
        {
            el.UpdateLayout();
            var dpi = VisualTreeHelper.GetDpi(el);
            int w = (int)Math.Ceiling(Math.Max(1, el.ActualWidth) * dpi.DpiScaleX), h = (int)Math.Ceiling(Math.Max(1, el.ActualHeight) * dpi.DpiScaleY);
            var rtb = new RenderTargetBitmap(w, h, 96 * dpi.DpiScaleX, 96 * dpi.DpiScaleY, PixelFormats.Pbgra32);
            // 透明視窗底下墊一張「桌面」底色，看起來比較接近實際效果
            var dv = new DrawingVisual();
            using (var dc = dv.RenderOpen())
            {
                Brush bg = desktopBg ? new LinearGradientBrush(Color.FromRgb(0x3A, 0x5A, 0x8C), Color.FromRgb(0x8C, 0x6A, 0x9E), 0) : Ui.Bg;
                dc.DrawRectangle(bg, null, new Rect(0, 0, el.ActualWidth, el.ActualHeight));
                dc.DrawRectangle(new VisualBrush(el), null, new Rect(0, 0, el.ActualWidth, el.ActualHeight));
            }
            rtb.Render(dv);
            var enc = new PngBitmapEncoder();
            enc.Frames.Add(BitmapFrame.Create(rtb));
            using var f = File.Create(Path.Combine(outDir, name + ".png"));
            enc.Save(f);
            Ok(true, $"截圖 {name}.png（{w}x{h}）");
        }
        catch (Exception e) { Ok(false, $"截圖 {name} 失敗：{e.Message}"); }
    }

    static void ScreenShot(string name)
    {
        try
        {
            var b = System.Windows.Forms.Screen.PrimaryScreen!.Bounds;
            using var bmp = new System.Drawing.Bitmap(b.Width, b.Height);
            using (var g = System.Drawing.Graphics.FromImage(bmp)) g.CopyFromScreen(b.Location, System.Drawing.Point.Empty, b.Size);
            bmp.Save(Path.Combine(outDir, name + ".png"), System.Drawing.Imaging.ImageFormat.Png);
            W($"（整個桌面截圖 {name}.png）");
        }
        catch (Exception e) { W($"（桌面截圖無法取得：{e.Message}）"); }
    }

    /// <summary>假歌詞：自己編的句子，不含任何真實歌詞。</summary>
    static Lyrics MockLyrics()
    {
        var en = new[] { "This is a mock lyric line for testing", "Another made up sentence goes here", "Clouds are floating over the screen",
            "Testing karaoke highlight sweep", "The quick test line number five", "Final mock line for the preview" };
        var zh = new[] { "這是一句測試用的假歌詞", "這裡是另一句自己編的句子", "雲朵在螢幕上飄著", "測試卡拉OK掃色效果", "快速的第五句測試", "預覽用的最後一句假歌詞" };
        return new Lyrics(en.Select((t, k) => new LyricLine(5000 + k * 5000L, t, zh[k])).ToList(), true, "測試資料", "測試資料");
    }

    static async Task RunAll(Dispatcher ui)
    {
        // 1. 字典
        var sw = Stopwatch.StartNew();
        var zh = LyricsEngine.Zh;
        Ok(zh.ToTw("这是测试说明") == "這是測試說明", $"簡繁字典載入（{sw.ElapsedMilliseconds} ms）");

        // 2. 假播放狀態＋假歌詞
        Settings.Load();
        Settings.Current.FloatLocked = false;
        var track = new Track("測試歌曲 Mock Song", "測試歌手", "", 60_000, "Spotify");
        NowPlaying.Report(new PlayState(track, true, 12_500, DateTime.UtcNow, 1, "Spotify.exe"), null);
        LyricsEngine.SetForTest(track, MockLyrics());
        var li = LyricsEngine.Info();
        Ok(li.Index == 1 && li.Progress > 0 && li.Progress < 1, $"目前句子計算：第 {li.Index} 句，掃色 {li.Progress:P0}");

        // 3. 浮動歌詞
        var fw = new FloatingWindow();
        fw.Show();
        fw.SetLine(li);
        await Pump(500);
        fw.SetLine(LyricsEngine.Info());
        Snap((FrameworkElement)fw.Content, "1-floating", true);
        Settings.Update(s => { s.FontSize = 44; s.HighlightColor = "#FF7BD3FF"; s.BackgroundOpacity = 0.35; });
        fw.ApplySettings();
        fw.SetLine(LyricsEngine.Info());
        await Pump(200);
        Snap((FrameworkElement)fw.Content, "2-floating-custom", true);
        ScreenShot("3-desktop-with-floating");

        // 3b. 工具列在下方 / 上方
        fw.ForceChrome(true);
        Settings.Update(s => s.ToolbarOnTop = false);
        fw.ApplySettings(); fw.SetLine(LyricsEngine.Info());
        await Pump(200);
        Snap((FrameworkElement)fw.Content, "2b-toolbar-bottom", true);
        var lyricsTopBefore = fw.LyricsRectOnScreen().Top;
        Settings.Update(s => s.ToolbarOnTop = true);
        fw.ApplySettings(); fw.SetLine(LyricsEngine.Info());
        await Pump(200);
        Snap((FrameworkElement)fw.Content, "2c-toolbar-top", true);
        var rect = fw.LyricsRectOnScreen();
        var tbPanel = (System.Windows.Controls.StackPanel)((System.Windows.Controls.Border)fw.Content).Child;
        Ok(tbPanel.Children[0] is System.Windows.Controls.StackPanel { Orientation: System.Windows.Controls.Orientation.Horizontal }, "工具列可移到歌詞上方");
        Ok(Math.Abs(rect.Top - lyricsTopBefore) < 3, $"互換時歌詞位置不跳動（差 {Math.Abs(rect.Top - lyricsTopBefore):0.0}）");
        fw.ForceChrome(false);
        Settings.Update(s => s.ToolbarOnTop = false);
        fw.ApplySettings();

        // 3c. 中英文字體分開、下載芫荽體與 Carlito、標楷體
        var e1 = await FontManager.EnsureAsync(FontManager.Iansui);
        Ok(e1 == null && FontManager.IansuiReady, "下載芫荽體" + (e1 == null ? "" : "：" + e1));
        var e2 = await FontManager.DownloadCarlitoForTest();
        Ok(e2 == null && FontManager.CarlitoReady, "下載 Carlito（Calibri 的替代字型）" + (e2 == null ? "" : "：" + e2));
        W($"這台電腦有 Calibri：{FontManager.CalibriInstalled}，有標楷體：{FontManager.KaiReady}");
        Settings.Update(s => { s.EnglishFont = FontManager.Calibri; s.ChineseFont = FontManager.Iansui; s.FontSize = 40; s.HighlightColor = "#FFFFD54F"; });
        fw.ApplySettings(); fw.SetLine(LyricsEngine.Info());
        await Pump(400);
        Snap((FrameworkElement)fw.Content, "2d-font-calibri-iansui", true);
        if (FontManager.KaiReady)
        {
            Settings.Update(s => s.ChineseFont = FontManager.Kai);
            fw.ApplySettings(); fw.SetLine(LyricsEngine.Info());
            await Pump(400);
            Snap((FrameworkElement)fw.Content, "2e-font-calibri-kai", true);
        }
        else W("（這台電腦沒有標楷體，略過標楷體截圖）");
        var fam = FontManager.Build(FontManager.Calibri, FontManager.Iansui);
        var tf = new Typeface(fam, FontStyles.Normal, FontWeights.Normal, FontStretches.Normal);
        var gtOk = tf.TryGetGlyphTypeface(out var gt0);
        W($"組合字型：{fam.Source}");
        Ok(fam.Source.Contains("Iansui"), "中文字體使用下載的芫荽體");
        Settings.Update(s => { s.EnglishFont = "Calibri"; s.ChineseFont = "Microsoft JhengHei UI"; });
        fw.ApplySettings();

        // 4. 鎖定後滑鼠穿透
        Settings.Update(s => s.FloatLocked = true);
        fw.ApplySettings();
        var h = new WindowInteropHelper(fw).Handle;
        var ex = GetWindowLong(h, -20);
        Ok((ex & 0x20) != 0, "鎖定後視窗設定為滑鼠穿透（WS_EX_TRANSPARENT）");
        Settings.Update(s => s.FloatLocked = false);
        fw.ApplySettings();
        Ok((GetWindowLong(h, -20) & 0x20) == 0, "解鎖後恢復可點擊");
        Ok(fw.Topmost, "浮動歌詞永遠在最上層");

        // 4b. 鎖定時的解鎖小圖示
        Settings.Update(s => s.FloatLocked = true);
        fw.ApplySettings(); fw.SetLine(LyricsEngine.Info());
        var badge = new UnlockBadge();
        badge.Show();
        badge.PlaceNear(fw.LyricsRectOnScreen(), new Rect(fw.Left, fw.Top, fw.ActualWidth, fw.ActualHeight));
        await Pump(300);
        var bh = new WindowInteropHelper(badge).Handle;
        Ok((GetWindowLong(bh, -20) & 0x20) == 0, "解鎖小圖示本身可以點（不穿透）");
        var lr = fw.LyricsRectOnScreen();
        Ok(badge.Left >= lr.Right - 1 && badge.Top > lr.Top - 30 && badge.Top < lr.Bottom, $"小圖示在歌詞右邊（歌詞右緣 {lr.Right:0}，圖示 {badge.Left:0},{badge.Top:0}）");
        ScreenShot("3b-desktop-locked-with-badge");
        UnlockBadge.Unlock();
        fw.ApplySettings();
        Ok(!Settings.Current.FloatLocked && (GetWindowLong(h, -20) & 0x20) == 0, "點小圖示後解除鎖定");
        badge.Close();
        fw.Close();

        // 5. 主視窗（歌詞、設定、搜尋）
        var mw = new MainWindow();
        mw.Show();
        mw.SelectTab(0);
        for (int k = 0; k < 6; k++) { mw.Tick(LyricsEngine.Info()); await Pump(60); }
        Snap((FrameworkElement)mw.Content, "4-main-lyrics");
        mw.SelectTab(1);
        await Pump(200);
        Snap((FrameworkElement)mw.Content, "5-main-spotify");
        mw.SelectTab(2);
        await Pump(300);
        Snap((FrameworkElement)mw.Content, "6-main-settings");

        // 6. 換歌詞清單（假資料）
        var mock = new List<Preview>
        {
            new(new Scored(new Candidate("QQ音樂", "1", "測試歌曲", "測試歌手", 60_000), 1.05), MockLyrics()),
            new(new Scored(new Candidate("LRCLIB", "2", "Mock Song", "Mock Artist", 61_000), 0.9),
                Lrc.Build(string.Join("\n", Enumerable.Range(0, 30).Select(k => $"[00:{k:00}.00]gana dara maba sanyo ganada{k % 3}")), null, "LRCLIB")),
            new(new Scored(new Candidate("網易雲", "3", "測試歌曲", "測試歌手", 60_000), 1.0), Lrc.Build("測試純文字歌詞一\n測試純文字歌詞二", null, "網易雲")),
        };
        var picker = new LyricsPicker(track, mock) { Owner = mw };
        picker.Show();
        await Pump(300);
        Snap((FrameworkElement)picker.Content, "7-lyrics-picker");
        picker.Close();
        mw.Hide();

        // 7. Spotify 登入回傳解析（模擬瀏覽器呼叫 127.0.0.1）
        try
        {
            using var listener = new TcpListener(IPAddress.Loopback, Spotify.Port);
            listener.Start();
            using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(10));
            var wait = Spotify.WaitCallbackAsync(listener, cts.Token);
            using var hc = new HttpClient();
            var page = await hc.GetStringAsync($"http://127.0.0.1:{Spotify.Port}/callback?code=MOCK_CODE_123&state=x");
            var q = await wait;
            Ok(q.GetValueOrDefault("code") == "MOCK_CODE_123" && page.Contains("雲朵詞"), "Spotify 登入回傳網址解析");
        }
        catch (Exception e) { Ok(false, "Spotify 登入回傳測試失敗：" + e.Message); }

        // 7b. 來源分類與勾選過濾
        Ok(MediaWatcher.Classify("Spotify.exe") == MediaWatcher.Kind.Spotify
           && MediaWatcher.Classify("chrome.exe") == MediaWatcher.Kind.YouTube
           && MediaWatcher.Classify("MSEdge") == MediaWatcher.Kind.YouTube
           && MediaWatcher.Classify("308046B0AF4A39CB") == MediaWatcher.Kind.Other, "播放來源分類（Spotify / 瀏覽器YouTube / 其他）");
        Settings.Update(s => { s.SourceSpotify = true; s.SourceYouTube = false; s.SourceOthers = false; });
        Ok(MediaWatcher.Allowed("Spotify.exe") && !MediaWatcher.Allowed("chrome.exe") && !MediaWatcher.Allowed("KKBOX.exe"), "只勾 Spotify：只接受 Spotify");
        Settings.Update(s => { s.SourceSpotify = false; s.SourceYouTube = true; });
        Ok(!MediaWatcher.Allowed("Spotify.exe") && MediaWatcher.Allowed("msedge.exe"), "只勾 YouTube：只接受瀏覽器 / YouTube");
        Settings.Update(s => { s.SourceSpotify = true; s.SourceYouTube = true; s.SourceOthers = true; });

        // 8. 媒體偵測（CI 主機通常沒有播放中的音樂，只確認能啟動）
        await MediaWatcher.StartAsync();
        await Pump(1500);
        W($"媒體偵測：工作階段 {MediaWatcher.SessionCount} 個 {(MediaWatcher.LastError.Length > 0 ? "錯誤：" + MediaWatcher.LastError : "")}");
        Ok(MediaWatcher.LastError.Length == 0, "Windows 媒體控制可以讀取");

        // 9. 線上更新檢查（只檢查不安裝）
        try
        {
            var r = await Task.Run(Updater.CheckNewer);
            W($"線上更新檢查：目前 {Updater.CurrentVersion}，GitHub 上{(r == null ? "沒有更新的版本" : $"有新版 {r.Version}")}");
        }
        catch (Exception e) { W("線上更新檢查失敗：" + e.Message); }

        // 10. 真實歌詞搜尋（只記錄來源與行數，不輸出歌詞內容）
        foreach (var (t, a, d) in new[] { ("周杰倫 Jay Chou【晴天】Official MV", "周杰倫 Jay Chou", 269_000L), ("Shape of You", "Ed Sheeran", 233_000L) })
        {
            var l = await Task.Run(() => new LyricsFinder(zh: zh).Find(t, a, d));
            W($"真實搜尋「{t}」：來源={l?.Source} 同步={l?.Synced} 翻譯={l?.TranslationSource} 行數={l?.Lines.Count}");
        }

        W(failures == 0 ? "全部通過" : $"失敗 {failures} 項");
    }

    [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr h, int i);
}
