using System;
using System.Globalization;
using System.Windows;
using System.Windows.Media;

namespace CloudLyrics.App;

/// <summary>
/// 有外框的文字（WPF 的 TextBlock 不能描邊）：先畫外框、再把字填在上面，
/// 所以外框只露在字的外側，粗細 = StrokeWidth。
/// </summary>
public sealed class OutlinedText : FrameworkElement
{
    string text = "";
    FontFamily fontFamily = new("Microsoft JhengHei UI");
    double fontSize = 32;
    FontWeight fontWeight = FontWeights.Bold;
    Brush fill = Brushes.White;
    Brush stroke = Brushes.Black;
    double strokeWidth;
    FormattedText? ft;
    Geometry? geo;
    double laidOutFor = -1;

    public bool Wrap { get; set; }
    public string Text { get => text; set { if (text != value) { text = value ?? ""; Reset(); } } }
    public FontFamily FontFamily { get => fontFamily; set { if (!Equals(fontFamily, value)) { fontFamily = value; Reset(); } } }
    public double FontSize { get => fontSize; set { if (fontSize != value) { fontSize = value; Reset(); } } }
    public FontWeight FontWeight { get => fontWeight; set { if (fontWeight != value) { fontWeight = value; Reset(); } } }
    public Brush Fill { get => fill; set { fill = value; InvalidateVisual(); } }
    public Brush Stroke { get => stroke; set { stroke = value; InvalidateVisual(); } }
    /// <summary>外框粗細（0 = 不描邊）。</summary>
    public double StrokeWidth { get => strokeWidth; set { if (strokeWidth != value) { strokeWidth = Math.Max(0, value); Reset(); } } }

    double Pad => strokeWidth;

    void Reset() { ft = null; geo = null; laidOutFor = -1; InvalidateMeasure(); InvalidateVisual(); }

    FormattedText Make(double maxWidth)
    {
        var f = new FormattedText(text.Length == 0 ? " " : text, CultureInfo.CurrentUICulture, FlowDirection.LeftToRight,
            new Typeface(fontFamily, FontStyles.Normal, fontWeight, FontStretches.Normal), fontSize, fill,
            VisualTreeHelper.GetDpi(this).PixelsPerDip);
        if (Wrap && maxWidth > 0 && !double.IsInfinity(maxWidth))
        {
            f.MaxTextWidth = maxWidth;
            f.TextAlignment = TextAlignment.Center;
        }
        return f;
    }

    void Layout(double width)
    {
        if (ft != null && laidOutFor == width) return;
        ft = Make(width - Pad * 2);
        geo = ft.BuildGeometry(new Point(Pad, Pad));
        geo.Freeze();
        laidOutFor = width;
    }

    protected override Size MeasureOverride(Size available)
    {
        if (Wrap)
        {
            var w = double.IsInfinity(available.Width) ? 2000 : available.Width;
            Layout(w);
            return new Size(w, ft!.Height + Pad * 2);
        }
        Layout(double.PositiveInfinity);
        return new Size(ft!.WidthIncludingTrailingWhitespace + Pad * 2, ft.Height + Pad * 2);
    }

    protected override Size ArrangeOverride(Size finalSize)
    {
        if (Wrap) Layout(finalSize.Width);
        return finalSize;
    }

    protected override void OnRender(DrawingContext dc)
    {
        if (geo == null) Layout(Wrap ? ActualWidth : double.PositiveInfinity);
        if (geo == null || text.Length == 0) return;
        if (strokeWidth > 0)
        {
            // 筆寬加倍：一半被字蓋住，露在外面的剛好是 StrokeWidth
            var pen = new Pen(stroke, strokeWidth * 2) { LineJoin = PenLineJoin.Round, StartLineCap = PenLineCap.Round, EndLineCap = PenLineCap.Round };
            dc.DrawGeometry(null, pen, geo);
        }
        dc.DrawGeometry(fill, null, geo);
    }
}
