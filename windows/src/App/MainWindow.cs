using System;
using System.Collections.Generic;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using CloudLyrics.Core;

namespace CloudLyrics.App;

/// <summary>共用的深色介面元件。</summary>
public static class Ui
{
    public static readonly Brush Bg = new SolidColorBrush(Color.FromRgb(0x14, 0x12, 0x1C));
    public static readonly Brush Panel = new SolidColorBrush(Color.FromRgb(0x1F, 0x1C, 0x29));
    public static readonly Brush Field = new SolidColorBrush(Color.FromRgb(0x2A, 0x27, 0x36));
    public static readonly Brush Gold = new SolidColorBrush(Color.FromRgb(0xFF, 0xD5, 0x4F));
    public static readonly Brush Dim = new SolidColorBrush(Color.FromArgb(0x99, 0xFF, 0xFF, 0xFF));
    public static readonly Brush Faint = new SolidColorBrush(Color.FromArgb(0x66, 0xFF, 0xFF, 0xFF));
    public static readonly Brush Purple = new SolidColorBrush(Color.FromRgb(0x5B, 0x3D, 0xF5));
    public static readonly FontFamily Font = new("Microsoft JhengHei UI, Segoe UI");

    public static TextBlock T(string text, double size = 14, Brush? color = null, bool bold = false, bool wrap = true) => new()
    {
        Text = text, FontSize = size, Foreground = color ?? Brushes.White, FontWeight = bold ? FontWeights.Bold : FontWeights.Normal,
        TextWrapping = wrap ? TextWrapping.Wrap : TextWrapping.NoWrap, TextTrimming = TextTrimming.CharacterEllipsis, FontFamily = Font,
    };

    public static Button B(string text, Action click, Brush? bg = null, Brush? fg = null)
    {
        var b = new Button
        {
            Content = text, Padding = new Thickness(14, 6, 14, 6), Margin = new Thickness(4), FontSize = 14, FontFamily = Font,
            Background = bg ?? Field, Foreground = fg ?? Brushes.White, BorderThickness = new Thickness(0), Cursor = Cursors.Hand,
        };
        b.Click += (_, _) => click();
        return b;
    }

    public static TextBox Box(string text = "") => new()
    {
        Text = text, Background = Field, Foreground = Brushes.White, CaretBrush = Brushes.White, BorderThickness = new Thickness(0),
        Padding = new Thickness(8, 6, 8, 6), FontSize = 14, Margin = new Thickness(4), FontFamily = Font,
    };

    public static CheckBox Check(string text, bool value, Action<bool> changed)
    {
        var c = new CheckBox { Content = T(text, 14, wrap: false), IsChecked = value, Margin = new Thickness(4, 6, 4, 6), VerticalContentAlignment = VerticalAlignment.Center };
        c.Checked += (_, _) => changed(true);
        c.Unchecked += (_, _) => changed(false);
        return c;
    }

    public static FrameworkElement SliderRow(string label, double min, double max, double value, Action<double> changed, string fmt = "0")
    {
        var lbl = T($"{label}：{value.ToString(fmt)}", 14);
        var s = new Slider { Minimum = min, Maximum = max, Value = value, Margin = new Thickness(4, 0, 4, 8), IsSnapToTickEnabled = false };
        s.ValueChanged += (_, e) => { lbl.Text = $"{label}：{e.NewValue.ToString(fmt)}"; changed(e.NewValue); };
        var p = new StackPanel { Margin = new Thickness(4, 6, 4, 0) };
        p.Children.Add(lbl);
        p.Children.Add(s);
        return p;
    }

    public static StackPanel Row(params UIElement[] items)
    {
        var p = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
        foreach (var i in items) p.Children.Add(i);
        return p;
    }

    public static TextBlock Header(string text) { var t = T(text, 16, Gold, true); t.Margin = new Thickness(4, 18, 4, 6); return t; }

    public static string Dur(long ms) { if (ms <= 0) return ""; var s = ms / 1000; return $"{s / 60}:{s % 60:00}"; }
}

public sealed class MainWindow : Window
{
    readonly Grid content = new();
    readonly List<Button> tabButtons = new();
    FrameworkElement[] pages = Array.Empty<FrameworkElement>();
    int tab;

    // 歌詞頁
    readonly TextBlock titleText = Ui.T("", 20, bold: true, wrap: false);
    readonly TextBlock subText = Ui.T("", 13, Ui.Dim, wrap: false);
    readonly StackPanel linesPanel = new() { Margin = new Thickness(0, 120, 0, 240) };
    readonly ScrollViewer linesScroll = new() { VerticalScrollBarVisibility = ScrollBarVisibility.Hidden };
    readonly TextBlock statusText = Ui.T("", 18, Brushes.White);
    readonly ProgressBar progress = new() { Height = 3, Minimum = 0, Maximum = 1, Foreground = Ui.Gold, Background = Ui.Field, BorderThickness = new Thickness(0) };
    readonly Button playBtn;
    readonly TextBlock offsetText = Ui.T("", 13, Ui.Dim, wrap: false);
    readonly List<(Grid kara, TextBlock baseT, TextBlock hiT, RectangleGeometry clip, TextBlock? tr)> lineViews = new();
    string shownKey = "";
    int shownIndex = -2;
    DateTime userScrollAt = DateTime.MinValue;

    public MainWindow()
    {
        Title = "雲朵詞";
        Width = 980; Height = 760; MinWidth = 640; MinHeight = 480;
        Background = Ui.Bg;
        FontFamily = Ui.Font;
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        try { Icon = CloudApp.IconImage(); } catch { }

        var root = new DockPanel();
        var bar = new StackPanel { Orientation = Orientation.Horizontal, Background = Ui.Panel };
        DockPanel.SetDock(bar, Dock.Top);
        foreach (var (name, i) in new[] { ("♪ 歌詞", 0), ("🔍 Spotify 搜尋", 1), ("⚙ 設定", 2) })
        {
            var b = Ui.B(name, () => SelectTab(i), Brushes.Transparent);
            b.Padding = new Thickness(18, 10, 18, 10);
            b.Margin = new Thickness(0);
            tabButtons.Add(b);
            bar.Children.Add(b);
        }
        root.Children.Add(bar);
        root.Children.Add(content);
        Content = root;

        playBtn = Ui.B("⏯", () => NowPlaying.Transport?.PlayPause());
        pages = new[] { BuildLyricsPage(), BuildSearchPage(), BuildSettingsPage() };
        foreach (var p in pages) content.Children.Add(p);
        SelectTab(0);

        linesScroll.PreviewMouseWheel += (_, _) => userScrollAt = DateTime.UtcNow;
        linesScroll.PreviewMouseDown += (_, _) => userScrollAt = DateTime.UtcNow;
        Closing += (_, e) => { e.Cancel = true; Hide(); CloudApp.HintTray(); };
    }

    public int Tab => tab;

    public void SelectTab(int i)
    {
        tab = i;
        for (int k = 0; k < pages.Length; k++) pages[k].Visibility = k == i ? Visibility.Visible : Visibility.Collapsed;
        for (int k = 0; k < tabButtons.Count; k++) tabButtons[k].Foreground = k == i ? Ui.Gold : Brushes.White;
        if (i == 1) RefreshSearchPage();
        if (i == 2) RefreshSettingsPage();
    }

    // =========================================================== 歌詞頁

    FrameworkElement BuildLyricsPage()
    {
        var dock = new DockPanel { Margin = new Thickness(18, 12, 18, 8) };

        var head = new DockPanel { Margin = new Thickness(0, 0, 0, 6) };
        var change = Ui.B("換歌詞", OpenPicker, Ui.Field, Ui.Gold);
        DockPanel.SetDock(change, Dock.Right);
        head.Children.Add(change);
        var ht = new StackPanel();
        ht.Children.Add(titleText);
        ht.Children.Add(subText);
        head.Children.Add(ht);
        DockPanel.SetDock(head, Dock.Top);
        dock.Children.Add(head);

        var foot = new StackPanel { Margin = new Thickness(0, 6, 0, 0) };
        foot.Children.Add(progress);
        var controls = Ui.Row(
            Ui.B("−0.5 秒", () => AdjustOffset(-500)),
            Ui.B("⏮", () => NowPlaying.Transport?.Prev()),
            playBtn,
            Ui.B("⏭", () => NowPlaying.Transport?.Next()),
            Ui.B("+0.5 秒", () => AdjustOffset(500)),
            offsetText,
            Ui.B("翻譯 開/關", () => Settings.Update(s => s.Translation = !s.Translation)),
            Ui.B("浮動歌詞 開/關", () => Settings.Update(s => s.FloatEnabled = !s.FloatEnabled)));
        controls.HorizontalAlignment = HorizontalAlignment.Center;
        foot.Children.Add(controls);
        DockPanel.SetDock(foot, Dock.Bottom);
        dock.Children.Add(foot);

        var center = new Grid();
        linesScroll.Content = linesPanel;
        center.Children.Add(linesScroll);
        statusText.HorizontalAlignment = HorizontalAlignment.Center;
        statusText.VerticalAlignment = VerticalAlignment.Center;
        statusText.TextAlignment = TextAlignment.Center;
        center.Children.Add(statusText);
        dock.Children.Add(center);
        return dock;
    }

    void AdjustOffset(long delta)
    {
        var t = NowPlaying.State.Track;
        if (t == null) return;
        Settings.Update(s => s.Offsets[t.Key] = s.Offsets.GetValueOrDefault(t.Key) + delta, notify: false);
    }

    void RebuildLines(Lyrics? l)
    {
        linesPanel.Children.Clear();
        lineViews.Clear();
        shownIndex = -2;
        if (l == null) return;
        var size = Settings.Current.MainFontSize;
        var lyricFont = FontManager.Build(Settings.Current.EnglishFont, Settings.Current.ChineseFont);
        foreach (var line in l.Lines)
        {
            var p = new StackPanel { Margin = new Thickness(0, 8, 0, 8), Cursor = Cursors.Hand };
            var baseT = Ui.T(string.IsNullOrWhiteSpace(line.Text) ? "♪ ♪ ♪" : line.Text, size, Ui.Dim, wrap: false);
            var hiT = Ui.T(baseT.Text, size, Ui.Gold, true, wrap: false);
            baseT.FontFamily = hiT.FontFamily = lyricFont;
            baseT.HorizontalAlignment = hiT.HorizontalAlignment = HorizontalAlignment.Center;
            var clip = new RectangleGeometry(new Rect(0, 0, 0, 0));
            hiT.Clip = clip;
            hiT.Visibility = Visibility.Collapsed;
            var kara = new Grid();
            kara.Children.Add(baseT);
            kara.Children.Add(hiT);
            p.Children.Add(new Viewbox { Child = kara, StretchDirection = StretchDirection.DownOnly });
            TextBlock? tr = null;
            if (!string.IsNullOrWhiteSpace(line.Translation))
            {
                tr = Ui.T(line.Translation!, size * 0.68, Ui.Faint);
                tr.FontFamily = lyricFont;
                tr.HorizontalAlignment = HorizontalAlignment.Center;
                tr.TextAlignment = TextAlignment.Center;
                p.Children.Add(tr);
            }
            var time = line.TimeMs;
            p.MouseLeftButtonUp += (_, _) =>
            {
                var t = NowPlaying.State.Track;
                if (l.Synced && t != null) NowPlaying.Transport?.SeekTo(Math.Max(0, time - Settings.Current.Offsets.GetValueOrDefault(t.Key)));
            };
            linesPanel.Children.Add(p);
            lineViews.Add((kara, baseT, hiT, clip, tr));
        }
    }

    /// <summary>每 50ms 由 CloudApp 呼叫。</summary>
    public void Tick(LineInfo li)
    {
        var ps = NowPlaying.State;
        var t = ps.Track;
        playBtn.Content = ps.Playing ? "⏸" : "▶";
        if (t == null)
        {
            titleText.Text = "雲朵詞";
            subText.Text = "在 Spotify、瀏覽器 YouTube、KKBOX 等播放音樂，就會自動顯示歌詞";
            if (shownKey != "") { RebuildLines(null); shownKey = ""; }
            statusText.Text = "目前沒有播放中的音樂";
            statusText.Visibility = Visibility.Visible;
            progress.Value = 0;
            offsetText.Text = "";
            return;
        }
        titleText.Text = t.Title;
        var l = LyricsEngine.Lyrics;
        subText.Text = string.Join(" · ", new[] { t.Artist, t.Source, l != null && LyricsEngine.Track?.Key == t.Key ? $"歌詞：{l.Source}" + (l.TranslationSource != null ? $"　翻譯：{l.TranslationSource}" : "") : "" }.Where(x => !string.IsNullOrWhiteSpace(x)));
        var off = Settings.Current.Offsets.GetValueOrDefault(t.Key);
        offsetText.Text = off == 0 ? "" : $"  時間 {(off > 0 ? "+" : "")}{off / 1000.0:0.0} 秒  ";
        progress.Value = t.DurationMs > 0 ? Math.Clamp((double)ps.PositionNow() / t.DurationMs, 0, 1) : 0;

        var fl = LyricsEngine.Status == LyricsStatus.Found && LyricsEngine.Track?.Key == t.Key ? l : null;
        var key = fl == null ? "" : t.Key + "|" + fl.Source + "|" + fl.Lines.Count + "|" + fl.TranslationSource + "|" + Settings.Current.MainFontSize + "|" + Settings.Current.EnglishFont + "|" + Settings.Current.ChineseFont + "|" + FontManager.IansuiReady + FontManager.CarlitoReady;
        if (key != shownKey) { RebuildLines(fl); shownKey = key; }
        foreach (var v in lineViews) if (v.tr != null) v.tr.Visibility = Settings.Current.Translation ? Visibility.Visible : Visibility.Collapsed;

        statusText.Visibility = fl == null ? Visibility.Visible : Visibility.Collapsed;
        statusText.Text = LyricsEngine.Status switch
        {
            LyricsStatus.Loading => "正在網路上尋找歌詞…",
            LyricsStatus.NotFound => "找不到這首歌的歌詞\n可按右上角「換歌詞」手動搜尋",
            _ => "",
        };
        if (fl == null || !fl.Synced) return;

        var i = li.Index;
        if (i != shownIndex)
        {
            if (shownIndex >= 0 && shownIndex < lineViews.Count) StyleLine(lineViews[shownIndex], false, shownIndex < i);
            for (int k = 0; k < lineViews.Count; k++) if (k != i) lineViews[k].baseT.Foreground = k < i ? Ui.Faint : Ui.Dim;
            if (i >= 0 && i < lineViews.Count)
            {
                StyleLine(lineViews[i], true, false);
                if ((DateTime.UtcNow - userScrollAt).TotalSeconds > 4) ScrollToLine(i);
            }
            shownIndex = i;
        }
        if (i >= 0 && i < lineViews.Count)
        {
            var v = lineViews[i];
            v.clip.Rect = new Rect(0, 0, v.hiT.ActualWidth * li.Progress, v.hiT.ActualHeight + 4);
        }
    }

    void StyleLine((Grid kara, TextBlock baseT, TextBlock hiT, RectangleGeometry clip, TextBlock? tr) v, bool current, bool past)
    {
        var size = Settings.Current.MainFontSize;
        v.baseT.FontSize = v.hiT.FontSize = current ? size + 6 : size;
        v.baseT.FontWeight = current ? FontWeights.Bold : FontWeights.Normal;
        v.baseT.Foreground = current ? Brushes.White : past ? Ui.Faint : Ui.Dim;
        v.hiT.Visibility = current ? Visibility.Visible : Visibility.Collapsed;
        if (v.tr != null) v.tr.Foreground = current ? new SolidColorBrush(Color.FromRgb(0xFF, 0xF3, 0xC4)) : Ui.Faint;
    }

    void ScrollToLine(int i)
    {
        try
        {
            var el = (FrameworkElement)linesPanel.Children[i];
            var p = el.TransformToAncestor(linesPanel).Transform(new Point(0, 0));
            linesScroll.ScrollToVerticalOffset(Math.Max(0, p.Y + linesPanel.Margin.Top - linesScroll.ViewportHeight * 0.38));
        }
        catch { }
    }

    void OpenPicker()
    {
        var t = NowPlaying.State.Track;
        if (t == null) { MessageBox.Show(this, "目前沒有播放中的歌曲。", "雲朵詞"); return; }
        new LyricsPicker(t) { Owner = this }.Show();
    }

    // =========================================================== Spotify 搜尋頁

    readonly StackPanel searchPage = new() { Margin = new Thickness(18, 12, 18, 8) };
    readonly TextBox searchBox = Ui.Box();
    readonly ListBox results = new() { Background = Ui.Bg, BorderThickness = new Thickness(0), Foreground = Brushes.White };
    readonly TextBlock searchStatus = Ui.T("", 13, Ui.Dim);
    List<Spotify.SpTrack> found = new();

    FrameworkElement BuildSearchPage()
    {
        var dock = new DockPanel { Margin = new Thickness(18, 12, 18, 8) };
        var top = new StackPanel();
        DockPanel.SetDock(top, Dock.Top);
        searchBox.MinWidth = 420;
        searchBox.KeyDown += (_, e) => { if (e.Key == Key.Enter) DoSearch(); };
        top.Children.Add(Ui.Row(searchBox, Ui.B("搜尋", DoSearch, Ui.Gold, Brushes.Black)));
        top.Children.Add(searchStatus);
        top.Children.Add(searchPage);
        dock.Children.Add(top);

        var bottom = Ui.Row(
            Ui.B("▶ 播放選取的歌", () => PlaySelected()),
            Ui.B("＋ 加入 Spotify 待播", QueueSelected));
        DockPanel.SetDock(bottom, Dock.Bottom);
        dock.Children.Add(bottom);

        results.MouseDoubleClick += (_, _) => PlaySelected();
        ScrollViewer.SetHorizontalScrollBarVisibility(results, ScrollBarVisibility.Disabled);
        dock.Children.Add(results);
        return dock;
    }

    void RefreshSearchPage()
    {
        searchPage.Children.Clear();
        if (Spotify.LoggedIn) return;
        searchPage.Children.Add(Ui.T("尚未登入 Spotify。登入後就能在這裡搜尋，並用電腦上的 Spotify 播放（需要 Premium）。\n只想看歌詞的話不用登入，直接在 Spotify 播歌即可。", 14, Ui.Dim));
        searchPage.Children.Add(Ui.B("到設定登入 Spotify", () => SelectTab(2), new SolidColorBrush(Color.FromRgb(0x1D, 0xB9, 0x54))));
    }

    async void DoSearch()
    {
        var q = searchBox.Text.Trim();
        if (q.Length == 0) return;
        if (!Spotify.LoggedIn) { searchStatus.Text = "請先到設定登入 Spotify"; return; }
        searchStatus.Text = "搜尋中…";
        try
        {
            found = await Spotify.SearchAsync(q);
            results.Items.Clear();
            foreach (var t in found)
            {
                var p = new StackPanel { Margin = new Thickness(4, 6, 4, 6) };
                p.Children.Add(Ui.T(t.Title, 15, bold: true, wrap: false));
                p.Children.Add(Ui.T($"{t.Artist} · {t.Album} · {Ui.Dur(t.DurationMs)}", 12, Ui.Dim, wrap: false));
                results.Items.Add(new ListBoxItem { Content = p, Foreground = Brushes.White });
            }
            searchStatus.Text = found.Count == 0 ? "沒有結果" : $"共 {found.Count} 首，雙擊播放";
        }
        catch (Exception e) { searchStatus.Text = "搜尋失敗：" + e.Message; }
    }

    async void PlaySelected()
    {
        var i = results.SelectedIndex;
        if (i < 0 || i >= found.Count) return;
        searchStatus.Text = "正在用 Spotify 播放…";
        try { await Spotify.PlayAsync(found, i); searchStatus.Text = "已開始播放"; SelectTab(0); }
        catch (Exception e) { searchStatus.Text = "播放失敗：" + e.Message; }
    }

    async void QueueSelected()
    {
        var i = results.SelectedIndex;
        if (i < 0 || i >= found.Count) return;
        try { await Spotify.QueueAsync(found[i]); searchStatus.Text = "已加入 Spotify 待播清單"; }
        catch (Exception e) { searchStatus.Text = "加入失敗：" + e.Message; }
    }

    // =========================================================== 設定頁

    readonly StackPanel settingsPanel = new() { Margin = new Thickness(18, 4, 18, 24), MaxWidth = 760, HorizontalAlignment = HorizontalAlignment.Left };
    public TextBlock UpdateStatus { get; } = Ui.T("", 13, Ui.Gold);

    FrameworkElement BuildSettingsPage() => new ScrollViewer { Content = settingsPanel, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };

    public void RefreshSettingsPage()
    {
        var s = Settings.Current;
        var p = settingsPanel;
        p.Children.Clear();

        p.Children.Add(Ui.Header("桌面浮動歌詞"));
        p.Children.Add(Ui.Check("顯示浮動歌詞", s.FloatEnabled, v => Settings.Update(x => x.FloatEnabled = v)));
        p.Children.Add(Ui.Check("鎖定（滑鼠可穿透，不會擋到底下的視窗）　快捷鍵 Ctrl+Alt+L 鎖定 / 解鎖", s.FloatLocked, v => Settings.Update(x => x.FloatLocked = v)));
        p.Children.Add(Ui.Check("鎖定時在歌詞旁顯示解鎖小圖示 🔒", s.ShowUnlockBadge, v => Settings.Update(x => x.ShowUnlockBadge = v)));
        p.Children.Add(Ui.Check("工具列放在歌詞上方（不勾＝在下方）", s.ToolbarOnTop, v => Settings.Update(x => x.ToolbarOnTop = v)));
        p.Children.Add(Ui.Check("顯示中文翻譯", s.FloatTranslation, v => Settings.Update(x => x.FloatTranslation = v)));
        p.Children.Add(Ui.Check("暫停播放時自動隱藏", s.HideWhenPaused, v => Settings.Update(x => x.HideWhenPaused = v)));
        p.Children.Add(Ui.Check("文字陰影（沒開文字邊框時才有作用）", s.Shadow, v => Settings.Update(x => x.Shadow = v)));

        p.Children.Add(FontRow("英文字體", FontManager.EnglishChoices(), s.EnglishFont, f => Settings.Update(x => x.EnglishFont = f)));
        p.Children.Add(FontRow("中文字體", FontManager.ChineseChoices(), s.ChineseFont, f => Settings.Update(x => x.ChineseFont = f)));
        var preview = Ui.T("預覽：雲朵在螢幕上飄著 Clouds float 123", 26, wrap: false);
        preview.FontFamily = FontManager.Build(s.EnglishFont, s.ChineseFont);
        preview.Margin = new Thickness(8, 4, 4, 8);
        p.Children.Add(preview);
        p.Children.Add(Ui.SliderRow("字體大小", 14, 96, s.FontSize, v => Settings.Update(x => x.FontSize = Math.Round(v))));
        p.Children.Add(Ui.SliderRow("寬度", 300, Math.Max(800, SystemParameters.VirtualScreenWidth), s.FloatWidth, v => Settings.Update(x => x.FloatWidth = Math.Round(v))));
        p.Children.Add(Ui.SliderRow("背景濃度（%）", 0, 100, Math.Round(s.BackgroundOpacity * 100), v => Settings.Update(x => x.BackgroundOpacity = Math.Round(v) / 100.0)));
        p.Children.Add(ColorRow("背景顏色", s.PanelColor, c => Settings.Update(x => x.PanelColor = c), PanelPresets));
        p.Children.Add(Ui.Check("文字邊框", s.Outline, v => Settings.Update(x => x.Outline = v)));
        p.Children.Add(ColorRow("邊框顏色", s.OutlineColor, c => Settings.Update(x => x.OutlineColor = c), OutlinePresets));
        p.Children.Add(Ui.SliderRow("邊框粗細（px）", 1, 8, s.OutlineWidth, v => Settings.Update(x => x.OutlineWidth = Math.Round(v * 2) / 2), "0.0"));
        p.Children.Add(ColorRow("文字顏色", s.BaseColor, c => Settings.Update(x => x.BaseColor = c)));
        p.Children.Add(ColorRow("唱到的顏色", s.HighlightColor, c => Settings.Update(x => x.HighlightColor = c)));
        p.Children.Add(ColorRow("翻譯顏色", s.TranslationColor, c => Settings.Update(x => x.TranslationColor = c)));
        p.Children.Add(Ui.B("浮動歌詞回到螢幕下方中央", () => CloudApp.ResetFloatPosition()));

        p.Children.Add(Ui.Header("要顯示哪些來源的歌詞"));
        var srcWarn = Ui.T(!s.SourceSpotify && !s.SourceYouTube && !s.SourceOthers ? "⚠ 三個都沒勾，不會顯示任何歌詞" : "", 13, new SolidColorBrush(Color.FromRgb(0xFF, 0xB7, 0x4D)));
        void SrcChanged() { var c = Settings.Current; srcWarn.Text = !c.SourceSpotify && !c.SourceYouTube && !c.SourceOthers ? "⚠ 三個都沒勾，不會顯示任何歌詞" : ""; }
        p.Children.Add(Ui.Check("Spotify", s.SourceSpotify, v => { Settings.Update(x => x.SourceSpotify = v); SrcChanged(); }));
        p.Children.Add(Ui.Check("YouTube（瀏覽器播放、YouTube Music）", s.SourceYouTube, v => { Settings.Update(x => x.SourceYouTube = v); SrcChanged(); }));
        p.Children.Add(Ui.Check("其他播放器（KKBOX、Apple Music 等）", s.SourceOthers, v => { Settings.Update(x => x.SourceOthers = v); SrcChanged(); }));
        p.Children.Add(Ui.T("註：Windows 只知道聲音來自哪個程式，瀏覽器播放的聲音都算在 YouTube。", 12, Ui.Faint));
        p.Children.Add(srcWarn);

        p.Children.Add(Ui.Header("歌詞"));
        p.Children.Add(Ui.Check("顯示中文翻譯（外文歌先用網易雲 / QQ 音樂的人工翻譯，沒有才用 Google 翻譯）", s.Translation, v => Settings.Update(x => x.Translation = v)));
        p.Children.Add(Ui.SliderRow("主視窗歌詞字體", 14, 40, s.MainFontSize, v => Settings.Update(x => x.MainFontSize = Math.Round(v))));

        p.Children.Add(Ui.Header("Spotify"));
        if (Spotify.LoggedIn)
        {
            p.Children.Add(Ui.T("✅ 已登入 Spotify", 14));
            p.Children.Add(Ui.B("登出", () => { Spotify.Logout(); RefreshSettingsPage(); }));
        }
        else
        {
            p.Children.Add(Ui.T("第一次使用要申請一組免費的 Client ID（約 3 分鐘，手機版用的那組也可以）：\n" +
                "1. 開 developer.spotify.com/dashboard，用你的 Spotify 帳號登入\n" +
                "2. 按「Create app」（或打開手機版建立的那個 App）\n" +
                $"3. Redirect URIs 加入：{Spotify.Redirect}（按下方按鈕複製）\n" +
                "4. 勾選「Web API」並儲存\n" +
                "5. 複製「Client ID」貼到下面，按「登入 Spotify」", 13, Ui.Dim));
            var idBox = Ui.Box(s.SpotifyClientId);
            idBox.Width = 380;
            var msg = Ui.T("", 13, Ui.Gold);
            p.Children.Add(Ui.Row(Ui.B("複製 Redirect URI", () => { try { Clipboard.SetText(Spotify.Redirect); msg.Text = "已複製"; } catch { } })));
            p.Children.Add(Ui.Row(Ui.T("Client ID：", 14, wrap: false), idBox));
            p.Children.Add(Ui.Row(Ui.B("登入 Spotify", async () =>
            {
                Settings.Update(x => x.SpotifyClientId = idBox.Text.Trim(), notify: false);
                msg.Text = "請在瀏覽器完成登入…";
                var err = await Spotify.LoginAsync();
                msg.Text = err ?? "登入成功！";
                if (err == null) RefreshSettingsPage();
            }, new SolidColorBrush(Color.FromRgb(0x1D, 0xB9, 0x54))), msg));
        }

        p.Children.Add(Ui.Header("一般"));
        p.Children.Add(Ui.Check("開機自動啟動（縮在右下角）", s.StartWithWindows, v => { Settings.Update(x => x.StartWithWindows = v); CloudApp.ApplyStartup(); }));
        p.Children.Add(Ui.Check("自動線上更新（背景下載，沒在播歌時自動更新並重新開啟）", s.AutoUpdate, v => Settings.Update(x => x.AutoUpdate = v)));
        p.Children.Add(Ui.T($"雲朵詞 Windows 版 {Updater.CurrentVersion}", 14));
        p.Children.Add(UpdateStatus);
        p.Children.Add(Ui.B("檢查更新 / 立即更新", () => Updater.CheckNow(manual: true)));
        p.Children.Add(Ui.T("快捷鍵：Ctrl+Alt+L 鎖定 / 解鎖浮動歌詞，Ctrl+Alt+H 顯示 / 隱藏浮動歌詞", 13, Ui.Dim));
        p.Children.Add(Ui.T("歌詞來源：網易雲音樂、QQ 音樂、LRCLIB；簡繁轉換字典：zhconv（GPLv2）", 12, Ui.Faint));
    }

    /// <summary>字體選擇列：缺字型時顯示下載 / 安裝按鈕與進度。</summary>
    FrameworkElement FontRow(string label, List<string> choices, string current, Action<string> set)
    {
        current = FontManager.DisplayOf(current);
        var box = new ComboBox { ItemsSource = choices, SelectedItem = choices.Contains(current) ? current : null, Width = 300, Margin = new Thickness(4), Text = current };
        var status = Ui.T("", 13, Ui.Gold, wrap: false);
        var get = Ui.B("下載 / 安裝", () => { }, Ui.Gold, Brushes.Black);
        get.Visibility = Visibility.Collapsed;
        void Refresh(string name)
        {
            var miss = FontManager.Missing(name);
            status.Text = miss ?? "";
            get.Content = name == FontManager.Kai ? "安裝標楷體（需系統管理員）" : name == FontManager.Calibri ? "下載 Carlito（外觀同 Calibri）" : "下載芫荽體";
            get.Visibility = miss == null ? Visibility.Collapsed : Visibility.Visible;
        }
        async void Ensure(string name)
        {
            get.IsEnabled = false;
            status.Text = name == FontManager.Kai ? "正在安裝 Windows 繁體中文補充字型，可能需要幾分鐘…" : "下載中…";
            var err = await FontManager.EnsureAsync(name, new Progress<int>(pct => status.Text = $"下載中 {pct}%"));
            get.IsEnabled = true;
            if (err != null) { status.Text = err; return; }
            status.Text = "完成！";
            set(name);
            RefreshSettingsPage();
        }
        get.Click += (_, _) => { if (box.SelectedItem is string f) Ensure(f); };
        box.SelectionChanged += (_, _) =>
        {
            if (box.SelectedItem is not string f) return;
            set(f);
            Refresh(f);
            // 芫荽、Carlito 是免費開源字型：選了就直接下載；標楷體要系統管理員權限，等使用者按按鈕
            if (FontManager.Missing(f) != null && f != FontManager.Kai) Ensure(f);
        };
        Refresh(current);
        return Ui.Row(Ui.T(label + "：", 14, wrap: false), box, get, status);
    }

    static readonly string[] Presets = { "#FFFFFFFF", "#FFFFD54F", "#FFFF7EA6", "#FF7BD3FF", "#FF8CFF98", "#FFB39DFF", "#FFFF9E5E", "#FF000000" };

    static readonly string[] OutlinePresets = { "#FF000000", "#FFFFFFFF", "#FF5B3DF5", "#FF1A73E8", "#FFE91E63", "#FF2E7D32", "#FFFF9800" };
    static readonly string[] PanelPresets = { "#FF100E18", "#FF0B2545", "#FF3B1F2B", "#FF5B3DF5", "#FFFFFFFF" };

    FrameworkElement ColorRow(string label, string current, Action<string> set, string[]? presets = null)
    {
        var row = Ui.Row(Ui.T(label + "：", 14, wrap: false));
        row.Margin = new Thickness(0, 4, 0, 4);
        var box = Ui.Box(current);
        box.Width = 110;
        foreach (var c in presets ?? Presets)
        {
            var sw = new Border
            {
                Width = 24, Height = 24, CornerRadius = new CornerRadius(12), Margin = new Thickness(3), Cursor = Cursors.Hand,
                Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString(c)), BorderBrush = Brushes.Gray, BorderThickness = new Thickness(1),
            };
            sw.MouseLeftButtonUp += (_, _) => { box.Text = c; set(c); };
            row.Children.Add(sw);
        }
        box.LostFocus += (_, _) =>
        {
            try { ColorConverter.ConvertFromString(box.Text.Trim()); set(box.Text.Trim()); } catch { box.Text = current; }
        };
        row.Children.Add(box);
        return row;
    }
}

/// <summary>換歌詞：列出所有來源的歌詞，可預覽、選擇。</summary>
public sealed class LyricsPicker : Window
{
    readonly Track track;
    readonly TextBox titleBox, artistBox;
    readonly ListBox list = new() { Background = Ui.Bg, BorderThickness = new Thickness(0), Foreground = Brushes.White };
    readonly TextBlock status = Ui.T("", 13, Ui.Gold);
    List<Preview> previews = new();

    public LyricsPicker(Track t, List<Preview>? mock = null)
    {
        track = t;
        Title = "選擇歌詞 — 雲朵詞";
        Width = 640; Height = 680;
        Background = Ui.Bg;
        FontFamily = Ui.Font;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        var q = TextUtil.CleanQuery(t.Title, t.Artist);
        titleBox = Ui.Box(q.Title); titleBox.Width = 300;
        artistBox = Ui.Box(q.Artist); artistBox.Width = 300;

        var dock = new DockPanel { Margin = new Thickness(14) };
        var top = new StackPanel();
        top.Children.Add(Ui.Row(Ui.T("歌名：", 14, wrap: false), titleBox));
        top.Children.Add(Ui.Row(Ui.T("歌手：", 14, wrap: false), artistBox, Ui.B("重新搜尋", Search, Ui.Gold, Brushes.Black)));
        top.Children.Add(status);
        DockPanel.SetDock(top, Dock.Top);
        dock.Children.Add(top);
        var bottom = Ui.Row(Ui.B("套用選取的歌詞", Apply, Ui.Gold, Brushes.Black), Ui.B("關閉", Close));
        DockPanel.SetDock(bottom, Dock.Bottom);
        dock.Children.Add(bottom);
        ScrollViewer.SetHorizontalScrollBarVisibility(list, ScrollBarVisibility.Disabled);
        list.MouseDoubleClick += (_, _) => Apply();
        dock.Children.Add(list);
        Content = dock;

        if (mock != null) Display(mock);
        else Loaded += (_, _) => Search();
    }

    async void Search()
    {
        status.Text = "正在查詢網易雲、QQ 音樂、LRCLIB…";
        list.Items.Clear();
        var r = await LyricsEngine.PreviewsAsync(titleBox.Text.Trim(), artistBox.Text.Trim(), track.DurationMs);
        Display(r);
    }

    public void Display(List<Preview> r)
    {
        previews = r;
        list.Items.Clear();
        foreach (var p in r)
        {
            var l = p.Lyrics!;
            var panel = new StackPanel { Margin = new Thickness(4, 8, 4, 8) };
            panel.Children.Add(Ui.T(p.S.C.Title, 15, bold: true, wrap: false));
            panel.Children.Add(Ui.T($"{p.S.C.Artist} · {p.S.C.Source} · {Ui.Dur(p.S.C.DurationMs)} · 符合 {Math.Clamp(p.S.Score / 1.07, 0, 1):P0}", 12, Ui.Dim, wrap: false));
            var tags = new List<string> { l.Synced ? "同步" : "無時間軸", p.Romanized ? "" : p.Script };
            if (l.HasTranslation) tags.Add("附中文翻譯");
            if (p.Romanized) tags.Add("⚠ 羅馬拼音");
            panel.Children.Add(Ui.T(string.Join("｜", tags.Where(x => x.Length > 0)), 12,
                p.Romanized ? new SolidColorBrush(Color.FromRgb(0xFF, 0xB7, 0x4D)) : Ui.Gold, wrap: false));
            var sample = string.Join(" / ", l.Lines.Select(x => x.Text).Where(x => !string.IsNullOrWhiteSpace(x)).Skip(3).Take(2));
            if (sample.Length > 0) panel.Children.Add(Ui.T(sample, 12, Ui.Faint, wrap: false));
            list.Items.Add(new ListBoxItem { Content = panel, Foreground = Brushes.White });
        }
        status.Text = r.Count == 0 ? "沒有找到歌詞，試試修改歌名或歌手" : $"共 {r.Count} 份歌詞，雙擊或按「套用」";
    }

    async void Apply()
    {
        var i = list.SelectedIndex;
        if (i < 0 || i >= previews.Count) { status.Text = "請先選一份歌詞"; return; }
        status.Text = "套用中…";
        if (await LyricsEngine.ChooseAsync(track, previews[i], previews)) Close();
        else status.Text = "套用失敗，換一個試試";
    }
}
