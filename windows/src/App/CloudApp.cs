using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Microsoft.Win32;
using Forms = System.Windows.Forms;

namespace CloudLyrics.App;

public static class Program
{
    [STAThread]
    public static int Main(string[] args)
    {
        var argList = args.ToList();
        if (argList.Contains("--selftest")) return SelfTest.Run(argList);

        // 只允許開一個；第二次開啟時叫出原本的主視窗
        bool updated = argList.Contains("--updated");
        var mutex = new Mutex(false, "CloudLyrics.SingleInstance");
        bool owned;
        try { owned = mutex.WaitOne(updated ? TimeSpan.FromSeconds(20) : TimeSpan.Zero); }
        catch (AbandonedMutexException) { owned = true; }
        var showEvent = new EventWaitHandle(false, EventResetMode.AutoReset, "CloudLyrics.Show");
        if (!owned) { showEvent.Set(); return 0; }

        var app = new CloudApp(argList, showEvent);
        var code = app.Run();
        GC.KeepAlive(mutex);
        return code;
    }
}

public sealed class CloudApp : Application
{
    static CloudApp? instance;
    readonly List<string> args;
    readonly EventWaitHandle showEvent;
    MainWindow? main;
    FloatingWindow? floating;
    UnlockBadge? badge;
    Forms.NotifyIcon? tray;
    DateTime lastPlaying = DateTime.MinValue;
    int badgeTick;
    bool hotkeyHidden;

    public CloudApp(List<string> args, EventWaitHandle showEvent)
    {
        this.args = args;
        this.showEvent = showEvent;
        instance = this;
        ShutdownMode = ShutdownMode.OnExplicitShutdown;
        DispatcherUnhandledException += (_, e) => { Log.I("未處理的錯誤：" + e.Exception); e.Handled = true; };
    }

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        Settings.Load();
        LyricsEngine.Init();
        _ = MediaWatcher.StartAsync();

        main = new MainWindow();
        floating = new FloatingWindow();
        Settings.Changed += () => Dispatcher.InvokeAsync(() => floating?.ApplySettings());
        Updater.StatusChanged += () => Dispatcher.InvokeAsync(() => { if (main != null) main.UpdateStatus.Text = Updater.Status; });

        foreach (var f in new[] { Settings.Current.EnglishFont, Settings.Current.ChineseFont })
            if (FontManager.Missing(f) != null && f != FontManager.Kai)
                _ = FontManager.EnsureAsync(f).ContinueWith(t => { if (t.Result == null) Dispatcher.InvokeAsync(() => Settings.Save()); });
        SetupTray();
        RegisterHotkeys();
        Updater.Start(Dispatcher);
        ApplyStartup();

        if (!args.Contains("--tray")) main.Show();
        if (args.Contains("--updated")) Balloon($"已更新到 {Updater.CurrentVersion}");

        // 叫出主視窗（第二次開啟時）
        var t = new Thread(() =>
        {
            while (true)
            {
                showEvent.WaitOne();
                Dispatcher.InvokeAsync(() => ShowMain(0));
            }
        }) { IsBackground = true };
        t.Start();

        var timer = new DispatcherTimer(TimeSpan.FromMilliseconds(50), DispatcherPriority.Render, (_, _) => Tick(), Dispatcher);
        timer.Start();
    }

    void Tick()
    {
        var li = LyricsEngine.Info();
        var s = Settings.Current;
        if (li.Playing) lastPlaying = DateTime.UtcNow;
        bool active = li.Track != null && (li.Playing || !s.HideWhenPaused || (DateTime.UtcNow - lastPlaying).TotalSeconds < 8);
        bool show = s.FloatEnabled && active && !hotkeyHidden;
        if (floating != null)
        {
            if (show && !floating.IsVisible) floating.Show();
            else if (!show && floating.IsVisible) floating.Hide();
            if (show) floating.SetLine(li);
            // 鎖定時在歌詞旁顯示解鎖小圖示
            bool wantBadge = show && s.FloatLocked && s.ShowUnlockBadge;
            if (wantBadge)
            {
                badge ??= new UnlockBadge();
                if (!badge.IsVisible) badge.Show();   // 先顯示再定位，否則 Windows 會套用預設位置
                badge.PlaceNear(floating.LyricsRectOnScreen(), new Rect(floating.Left, floating.Top, floating.ActualWidth, floating.ActualHeight));
                if (++badgeTick % 40 == 0) badge.Topmost = true;
            }
            else if (badge?.IsVisible == true) badge.Hide();
        }
        if (main != null && main.IsVisible && main.Tab == 0) main.Tick(li);
        if (tray != null)
        {
            var tip = li.Track == null ? "雲朵詞" : $"雲朵詞 - {li.Track.Title}";
            tray.Text = tip.Length > 63 ? tip[..63] : tip;
        }
    }

    // ---------------- 系統匣 ----------------

    void SetupTray()
    {
        tray = new Forms.NotifyIcon { Text = "雲朵詞", Visible = true };
        try
        {
            using var s = typeof(CloudApp).Assembly.GetManifestResourceStream("cloud.ico");
            if (s != null) tray.Icon = new System.Drawing.Icon(s);
        }
        catch { }
        var menu = new Forms.ContextMenuStrip();
        menu.Items.Add("顯示主視窗", null, (_, _) => ShowMain(0));
        menu.Items.Add("浮動歌詞 開 / 關", null, (_, _) => Settings.Update(x => x.FloatEnabled = !x.FloatEnabled));
        menu.Items.Add("浮動歌詞 鎖定 / 解鎖", null, (_, _) => Settings.Update(x => x.FloatLocked = !x.FloatLocked));
        menu.Items.Add("浮動歌詞回到螢幕下方", null, (_, _) => ResetFloatPosition());
        menu.Items.Add(new Forms.ToolStripSeparator());
        menu.Items.Add("上一首", null, (_, _) => NowPlaying.Transport?.Prev());
        menu.Items.Add("播放 / 暫停", null, (_, _) => NowPlaying.Transport?.PlayPause());
        menu.Items.Add("下一首", null, (_, _) => NowPlaying.Transport?.Next());
        menu.Items.Add(new Forms.ToolStripSeparator());
        menu.Items.Add("換歌詞…", null, (_, _) => { ShowMain(0); });
        menu.Items.Add("設定", null, (_, _) => ShowMain(2));
        menu.Items.Add("檢查更新", null, (_, _) => Updater.CheckNow(manual: true));
        menu.Items.Add("結束", null, (_, _) => Quit());
        tray.ContextMenuStrip = menu;
        tray.MouseClick += (_, e) => { if (e.Button == Forms.MouseButtons.Left) ShowMain(0); };
    }

    public static void Balloon(string text)
    {
        try { instance?.tray?.ShowBalloonTip(3000, "雲朵詞", text, Forms.ToolTipIcon.Info); } catch { }
    }

    static bool hinted;
    public static void HintTray()
    {
        if (hinted) return;
        hinted = true;
        Balloon("雲朵詞還在右下角執行，浮動歌詞會繼續顯示。按右鍵可以結束。");
    }

    public static bool MainVisible => instance?.main?.IsVisible == true;

    public static void ShowMain(int tab)
    {
        var m = instance?.main;
        if (m == null) return;
        m.Show();
        if (m.WindowState == WindowState.Minimized) m.WindowState = WindowState.Normal;
        m.Activate();
        m.SelectTab(tab);
    }

    public static void Quit()
    {
        try { if (instance?.tray != null) { instance.tray.Visible = false; instance.tray.Dispose(); } } catch { }
        instance?.Shutdown();
    }

    public static ImageSource IconImage()
    {
        using var s = typeof(CloudApp).Assembly.GetManifestResourceStream("cloud.ico")!;
        var d = BitmapDecoder.Create(s, BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
        return d.Frames.OrderByDescending(f => f.PixelWidth).First();
    }

    public static void ResetFloatPosition()
    {
        Settings.Update(x => { x.FloatLeft = double.NaN; x.FloatTop = double.NaN; });
        var f = instance?.floating;
        if (f == null) return;
        var wa = SystemParameters.WorkArea;
        f.Left = wa.Left + (wa.Width - f.Width) / 2;
        f.Top = wa.Bottom - 190;
    }

    public static void ApplyStartup()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run", true);
            if (key == null) return;
            if (Settings.Current.StartWithWindows && Environment.ProcessPath != null) key.SetValue("CloudLyrics", $"\"{Environment.ProcessPath}\" --tray");
            else if (key.GetValue("CloudLyrics") != null) key.DeleteValue("CloudLyrics");
        }
        catch { }
    }

    // ---------------- 全域快捷鍵 ----------------

    [DllImport("user32.dll")] static extern bool RegisterHotKey(IntPtr hWnd, int id, uint mods, uint vk);
    const uint MOD_ALT = 1, MOD_CONTROL = 2, MOD_NOREPEAT = 0x4000;

    void RegisterHotkeys()
    {
        if (main == null) return;
        var h = new WindowInteropHelper(main).EnsureHandle();
        RegisterHotKey(h, 1, MOD_CONTROL | MOD_ALT | MOD_NOREPEAT, 0x4C); // L
        RegisterHotKey(h, 2, MOD_CONTROL | MOD_ALT | MOD_NOREPEAT, 0x48); // H
        HwndSource.FromHwnd(h)?.AddHook((IntPtr hwnd, int msg, IntPtr wp, IntPtr lp, ref bool handled) =>
        {
            if (msg == 0x0312) // WM_HOTKEY
            {
                if (wp.ToInt32() == 1) { Settings.Update(x => x.FloatLocked = !x.FloatLocked); Balloon(Settings.Current.FloatLocked ? "浮動歌詞已鎖定（滑鼠可穿透）" : "浮動歌詞已解鎖，可以拖曳"); }
                if (wp.ToInt32() == 2) hotkeyHidden = !hotkeyHidden;
                handled = true;
            }
            return IntPtr.Zero;
        });
    }
}
