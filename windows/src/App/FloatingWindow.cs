using System;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Effects;
using System.Windows.Threading;

namespace CloudLyrics.App;

/// <summary>
/// 桌面浮動歌詞：永遠在最上層、透明背景、卡拉OK 掃色、下方中文翻譯。
/// 滑鼠移上去出現工具列；鎖定後滑鼠可穿透（點到底下的視窗）。
/// </summary>
public sealed class FloatingWindow : Window
{
    readonly OutlinedText baseText = new() { FontWeight = FontWeights.Bold };
    readonly OutlinedText hiText = new() { FontWeight = FontWeights.Bold };
    readonly OutlinedText transText = new() { FontWeight = FontWeights.SemiBold, Wrap = true };
    readonly Slider densitySlider = new() { Minimum = 0, Maximum = 100, Width = 110, VerticalAlignment = VerticalAlignment.Center, Focusable = false, IsMoveToPointEnabled = true, Margin = new Thickness(4, 0, 6, 0) };
    readonly TextBlock densityText = new() { Foreground = Brushes.White, FontSize = 12, VerticalAlignment = VerticalAlignment.Center, Width = 34 };
    bool syncingSlider;
    readonly Grid karaoke = new();
    readonly Viewbox lineBox = new() { StretchDirection = StretchDirection.DownOnly, Stretch = Stretch.Uniform };
    readonly Border panel = new();
    readonly StackPanel toolbar = new() { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 4, 0, 0) };
    readonly Button playBtn;
    readonly RectangleGeometry clip = new(new Rect(0, 0, 0, 0));
    readonly DispatcherTimer topmostTimer;
    readonly StackPanel stack = new();
    bool locked;
    bool hovering;
    bool forceChrome;
    bool? toolbarOnTop;

    public FloatingWindow()
    {
        Title = "雲朵詞 浮動歌詞";
        WindowStyle = WindowStyle.None;
        AllowsTransparency = true;
        Background = Brushes.Transparent;
        Topmost = true;
        ShowInTaskbar = false;
        ShowActivated = false;
        ResizeMode = ResizeMode.NoResize;
        SizeToContent = SizeToContent.Height;

        foreach (var t in new[] { baseText, hiText }) t.HorizontalAlignment = HorizontalAlignment.Center;
        hiText.Clip = clip;
        karaoke.Children.Add(baseText);
        karaoke.Children.Add(hiText);
        lineBox.Child = karaoke;

        transText.HorizontalAlignment = HorizontalAlignment.Stretch;
        transText.Margin = new Thickness(0, 2, 0, 0);

        playBtn = ToolButton("⏯", "播放 / 暫停", () => NowPlaying.Transport?.PlayPause());
        toolbar.Children.Add(ToolButton("⏮", "上一首", () => NowPlaying.Transport?.Prev()));
        toolbar.Children.Add(playBtn);
        toolbar.Children.Add(ToolButton("⏭", "下一首", () => NowPlaying.Transport?.Next()));
        toolbar.Children.Add(ToolButton("A−", "字變小", () => Settings.Update(s => s.FontSize = Math.Max(14, s.FontSize - 2))));
        toolbar.Children.Add(ToolButton("A+", "字變大", () => Settings.Update(s => s.FontSize = Math.Min(96, s.FontSize + 2))));
        toolbar.Children.Add(ToolButton("⟷−", "變窄", () => Settings.Update(s => s.FloatWidth = Math.Max(300, s.FloatWidth - 100))));
        toolbar.Children.Add(ToolButton("⟷+", "變寬", () => Settings.Update(s => s.FloatWidth = Math.Min(SystemParameters.VirtualScreenWidth, s.FloatWidth + 100))));
        toolbar.Children.Add(ToolButton("譯", "顯示 / 隱藏翻譯", () => Settings.Update(s => s.FloatTranslation = !s.FloatTranslation)));
        toolbar.Children.Add(ToolButton("⇅", "工具列和歌詞上下互換", () => Settings.Update(s => s.ToolbarOnTop = !s.ToolbarOnTop)));
        // 背景濃度：直接在工具列拖拉調整
        toolbar.Children.Add(new TextBlock { Text = "濃度", Foreground = Brushes.White, FontSize = 13, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(8, 0, 0, 0) });
        densitySlider.ToolTip = "背景濃度（拖拉調整）";
        densitySlider.ValueChanged += (_, e) =>
        {
            densityText.Text = $"{Math.Round(e.NewValue)}%";
            if (syncingSlider) return;
            Settings.Update(s => s.BackgroundOpacity = Math.Round(e.NewValue) / 100.0);
        };
        toolbar.Children.Add(densitySlider);
        toolbar.Children.Add(densityText);
        toolbar.Children.Add(ToolButton("🔒", "鎖定（滑鼠穿透，Ctrl+Alt+L 解鎖）", () => Settings.Update(s => s.FloatLocked = true)));
        toolbar.Children.Add(ToolButton("⚙", "設定", () => CloudApp.ShowMain(2)));
        toolbar.Children.Add(ToolButton("✕", "關閉浮動歌詞", () => Settings.Update(s => s.FloatEnabled = false)));
        toolbar.Visibility = Visibility.Hidden;

        panel.Child = stack;
        panel.CornerRadius = new CornerRadius(14);
        panel.Padding = new Thickness(16, 8, 16, 8);
        Content = panel;

        MouseEnter += (_, _) => { hovering = true; UpdateChrome(); };
        MouseLeave += (_, _) => { hovering = false; UpdateChrome(); };
        MouseLeftButtonDown += (_, e) =>
        {
            if (locked || IsInsideControl(e.OriginalSource as DependencyObject)) return;
            try { DragMove(); } catch { }
            Settings.Update(s => { s.FloatLeft = Left; s.FloatTop = Top; }, notify: false);
        };

        SourceInitialized += (_, _) => ApplyLock(Settings.Current.FloatLocked, force: true);
        // 全螢幕影片 / 無邊框遊戲時仍維持最上層
        topmostTimer = new DispatcherTimer(TimeSpan.FromSeconds(2), DispatcherPriority.Background, (_, _) => KeepOnTop(), Dispatcher);
        topmostTimer.Start();

        ApplySettings();
        PlaceInitially();
    }

    Button ToolButton(string text, string tip, Action click)
    {
        var b = new Button
        {
            Content = text, ToolTip = tip, Margin = new Thickness(3, 0, 3, 0), Padding = new Thickness(10, 3, 10, 3),
            FontSize = 14, Foreground = Brushes.White, Background = new SolidColorBrush(Color.FromArgb(0x55, 0xFF, 0xFF, 0xFF)),
            BorderThickness = new Thickness(0), Cursor = Cursors.Hand, Focusable = false,
        };
        b.Click += (_, _) => click();
        return b;
    }

    void PlaceInitially()
    {
        var s = Settings.Current;
        Width = s.FloatWidth;
        var wa = SystemParameters.WorkArea;
        if (double.IsNaN(s.FloatLeft) || double.IsNaN(s.FloatTop) || !OnScreen(s.FloatLeft, s.FloatTop))
        {
            Left = wa.Left + (wa.Width - Width) / 2;
            Top = wa.Bottom - 190;
        }
        else { Left = s.FloatLeft; Top = s.FloatTop; }
    }

    static bool OnScreen(double x, double y) =>
        x > SystemParameters.VirtualScreenLeft - 200 && x < SystemParameters.VirtualScreenLeft + SystemParameters.VirtualScreenWidth - 50 &&
        y > SystemParameters.VirtualScreenTop - 50 && y < SystemParameters.VirtualScreenTop + SystemParameters.VirtualScreenHeight - 30;

    static Brush BrushOf(string hex, string fallback)
    {
        try { return new SolidColorBrush((Color)ColorConverter.ConvertFromString(hex)); }
        catch { return new SolidColorBrush((Color)ColorConverter.ConvertFromString(fallback)); }
    }

    public void ApplySettings()
    {
        var s = Settings.Current;
        var family = FontManager.Build(s.EnglishFont, s.ChineseFont);
        foreach (var t in new[] { baseText, hiText }) { t.FontFamily = family; t.FontSize = s.FontSize; }
        baseText.Fill = BrushOf(s.BaseColor, "#FFFFFFFF");
        hiText.Fill = BrushOf(s.HighlightColor, "#FFFFD54F");
        transText.FontFamily = family;
        transText.FontSize = Math.Max(12, s.FontSize * 0.6);
        transText.Fill = BrushOf(s.TranslationColor, "#E6FFFFFF");
        // 文字邊框：翻譯那行細一點（約 0.7 倍）
        var outline = BrushOf(s.OutlineColor, "#FF000000");
        var ow = s.Outline ? Math.Clamp(s.OutlineWidth, 0, 12) : 0;
        foreach (var t in new[] { baseText, hiText }) { t.Stroke = outline; t.StrokeWidth = ow; }
        transText.Stroke = outline;
        transText.StrokeWidth = Math.Round(ow * 0.7, 1);
        // 有邊框就不需要陰影
        Effect? fx = s.Shadow && !s.Outline ? new DropShadowEffect { BlurRadius = 6, ShadowDepth = 0, Color = Colors.Black, Opacity = 0.95 } : null;
        syncingSlider = true;
        densitySlider.Value = Math.Round(Math.Clamp(s.BackgroundOpacity, 0, 1) * 100);
        densityText.Text = $"{densitySlider.Value:0}%";
        syncingSlider = false;
        lineBox.Effect = fx;
        transText.Effect = fx;
        Width = s.FloatWidth;
        ApplyLock(s.FloatLocked);
        ArrangeToolbar(s.ToolbarOnTop);
        UpdateChrome();
    }

    /// <summary>工具列放在歌詞上方或下方；切換時歌詞維持在原本的螢幕位置。</summary>
    void ArrangeToolbar(bool onTop)
    {
        if (toolbarOnTop == onTop) return;
        bool first = toolbarOnTop == null;
        double before = first ? 0 : LyricsTopOnScreen();
        toolbarOnTop = onTop;
        stack.Children.Clear();
        toolbar.Margin = onTop ? new Thickness(0, 0, 0, 4) : new Thickness(0, 4, 0, 0);
        if (onTop) stack.Children.Add(toolbar);
        stack.Children.Add(lineBox);
        stack.Children.Add(transText);
        if (!onTop) stack.Children.Add(toolbar);
        if (!first && IsLoaded)
        {
            UpdateLayout();
            Top += before - LyricsTopOnScreen();
            Settings.Update(x => { x.FloatLeft = Left; x.FloatTop = Top; }, notify: false);
        }
    }

    double LyricsTopOnScreen()
    {
        try { return Top + lineBox.TranslatePoint(new Point(0, 0), this).Y; } catch { return Top; }
    }

    /// <summary>歌詞文字右邊的位置（螢幕座標，給解鎖小圖示用）。</summary>
    public Rect LyricsRectOnScreen()
    {
        try
        {
            var a = hiText.TranslatePoint(new Point(0, 0), this);
            var b = hiText.TranslatePoint(new Point(hiText.ActualWidth, hiText.ActualHeight), this);
            return new Rect(Left + a.X, Top + a.Y, Math.Max(0, b.X - a.X), Math.Max(1, b.Y - a.Y));
        }
        catch { return new Rect(Left, Top, Width, 40); }
    }

    /// <summary>自我測試用：不用滑鼠也顯示工具列。</summary>
    public void ForceChrome(bool on) { forceChrome = on; UpdateChrome(); }

    /// <summary>點在按鈕或滑桿上時不要拖動視窗。</summary>
    static bool IsInsideControl(DependencyObject? d)
    {
        while (d != null)
        {
            if (d is Button || d is Slider || d is System.Windows.Controls.Primitives.Thumb) return true;
            d = d is Visual || d is System.Windows.Media.Media3D.Visual3D ? VisualTreeHelper.GetParent(d) : LogicalTreeHelper.GetParent(d);
        }
        return false;
    }

    void UpdateChrome()
    {
        var s = Settings.Current;
        var showChrome = (hovering || forceChrome) && !locked;
        toolbar.Visibility = showChrome ? Visibility.Visible : Visibility.Hidden;
        // 背景濃度完全照設定；只有在幾乎全透明時，滑鼠移上去才稍微加深好看清工具列
        var op = Math.Clamp(s.BackgroundOpacity, 0, 1);
        if (showChrome && op < 0.25) op = 0.25;
        Color c;
        try { c = (Color)ColorConverter.ConvertFromString(s.PanelColor); } catch { c = Color.FromRgb(0x10, 0x0E, 0x18); }
        panel.Background = new SolidColorBrush(Color.FromArgb((byte)Math.Round(255 * op), c.R, c.G, c.B));
    }

    // ---------------- 鎖定（滑鼠穿透） ----------------

    const int GWL_EXSTYLE = -20;
    const int WS_EX_TRANSPARENT = 0x20, WS_EX_TOOLWINDOW = 0x80, WS_EX_LAYERED = 0x80000, WS_EX_NOACTIVATE = 0x08000000;
    [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr h, int i);
    [DllImport("user32.dll")] static extern int SetWindowLong(IntPtr h, int i, int v);
    [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);
    static readonly IntPtr HWND_TOPMOST = new(-1);

    void ApplyLock(bool value, bool force = false)
    {
        if (value == locked && !force) return;
        locked = value;
        var h = new WindowInteropHelper(this).Handle;
        if (h == IntPtr.Zero) return;
        int ex = GetWindowLong(h, GWL_EXSTYLE) | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_LAYERED;
        ex = locked ? ex | WS_EX_TRANSPARENT : ex & ~WS_EX_TRANSPARENT;
        SetWindowLong(h, GWL_EXSTYLE, ex);
        if (locked) hovering = false;
        UpdateChrome();
    }

    public bool IsLocked => locked;

    void KeepOnTop()
    {
        if (!IsVisible) return;
        var h = new WindowInteropHelper(this).Handle;
        if (h != IntPtr.Zero) SetWindowPos(h, HWND_TOPMOST, 0, 0, 0, 0, 0x0001 | 0x0002 | 0x0010); // NOSIZE|NOMOVE|NOACTIVATE
    }

    // ---------------- 內容 ----------------

    public void SetLine(LineInfo li)
    {
        var s = Settings.Current;
        var cur = li.Current.Length == 0 ? "雲朵詞" : li.Current;
        if (baseText.Text != cur) { baseText.Text = cur; hiText.Text = cur; }
        var sub = li.Index < 0 ? li.Sub : (s.FloatTranslation && s.Translation ? li.Sub : null);
        transText.Text = sub ?? "";
        transText.Visibility = string.IsNullOrEmpty(sub) ? Visibility.Collapsed : Visibility.Visible;
        // 掃色：依文字實際寬度裁切
        karaoke.UpdateLayout();
        var w = hiText.ActualWidth;
        var h = Math.Max(1, hiText.ActualHeight);
        clip.Rect = new Rect(0, 0, w * Math.Clamp(li.Index < 0 ? 0 : li.Progress, 0, 1), h + 4);
        playBtn.Content = li.Playing ? "⏸" : "▶";
    }
}
