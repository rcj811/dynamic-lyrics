using System;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;

namespace CloudLyrics.App;

/// <summary>
/// 浮動歌詞鎖定（滑鼠穿透）時，顯示在歌詞旁邊的小鎖頭；它本身可以點，點一下解除鎖定。
/// </summary>
public sealed class UnlockBadge : Window
{
    readonly Border dot;

    public UnlockBadge()
    {
        Title = "雲朵詞 解除鎖定";
        WindowStyle = WindowStyle.None;
        AllowsTransparency = true;
        Background = Brushes.Transparent;
        Topmost = true;
        ShowInTaskbar = false;
        ShowActivated = false;
        ResizeMode = ResizeMode.NoResize;
        Width = 30; Height = 30;
        dot = new Border
        {
            Width = 28, Height = 28, CornerRadius = new CornerRadius(14), Cursor = Cursors.Hand,
            Background = new SolidColorBrush(Color.FromArgb(0xB0, 0x10, 0x0E, 0x18)),
            BorderBrush = new SolidColorBrush(Color.FromArgb(0x88, 0xFF, 0xFF, 0xFF)), BorderThickness = new Thickness(1),
            ToolTip = "解除鎖定（也可以按 Ctrl+Alt+L）",
            Child = new TextBlock { Text = "🔒", FontSize = 14, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center },
        };
        Content = dot;
        Opacity = 0.45;
        MouseEnter += (_, _) => Opacity = 1;
        MouseLeave += (_, _) => Opacity = 0.45;
        MouseLeftButtonUp += (_, _) => Unlock();
        SourceInitialized += (_, _) =>
        {
            var h = new WindowInteropHelper(this).Handle;
            SetWindowLong(h, -20, GetWindowLong(h, -20) | 0x80 | 0x08000000); // TOOLWINDOW | NOACTIVATE（不會搶走焦點）
        };
    }

    public static void Unlock() => Settings.Update(s => s.FloatLocked = false);

    /// <summary>放在歌詞文字右邊、垂直置中。</summary>
    public void PlaceNear(Rect lyrics, Rect window)
    {
        // 歌詞很長時可以放到歌詞框外面，不要壓到字；但不能超出螢幕
        double x = Math.Min(lyrics.Right + 10, SystemParameters.VirtualScreenLeft + SystemParameters.VirtualScreenWidth - Width);
        double y = lyrics.Top + (lyrics.Height - Height) / 2;
        if (Math.Abs(Left - x) > 0.5) Left = x;
        if (Math.Abs(Top - y) > 0.5) Top = y;
    }

    [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr h, int i);
    [DllImport("user32.dll")] static extern int SetWindowLong(IntPtr h, int i, int v);
}
