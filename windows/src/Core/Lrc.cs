using System.Text.RegularExpressions;

namespace CloudLyrics.Core;

/// <summary>一行歌詞。</summary>
public sealed record LyricLine(long TimeMs, string Text, string? Translation = null);

public sealed record Lyrics(IReadOnlyList<LyricLine> Lines, bool Synced, string Source, string? TranslationSource = null)
{
    public bool HasTranslation => Lines.Any(l => !string.IsNullOrWhiteSpace(l.Translation));
    public string PlainText => string.Join("\n", Lines.Select(l => l.Text));
}

/// <summary>LRC 格式解析。</summary>
public static class Lrc
{
    static readonly Regex TagRegex = new(@"^\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]", RegexOptions.Compiled);
    static readonly Regex OffsetRegex = new(@"\[offset:\s*([+-]?\d+)\s*\]", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    static readonly Regex MetaRegex = new(@"^\[(ti|ar|al|by|re|ve|length|au|la|id|kana|#)[:：].*\]$", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    static readonly Regex WordTimeRegex = new(@"<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>", RegexOptions.Compiled);
    static readonly Regex Spaces = new(@"\s+", RegexOptions.Compiled);

    public static List<(long Time, string Text)> Parse(string? text)
    {
        var outList = new List<(long, string)>();
        if (string.IsNullOrWhiteSpace(text)) return outList;
        long offset = 0;
        var om = OffsetRegex.Match(text);
        if (om.Success) long.TryParse(om.Groups[1].Value, out offset);
        foreach (var raw in text.Replace("\r", "").Split('\n'))
        {
            var line = raw.Trim();
            if (line.Length == 0 || MetaRegex.IsMatch(line)) continue;
            var rest = line;
            var times = new List<long>();
            while (true)
            {
                var m = TagRegex.Match(rest);
                if (!m.Success) break;
                long min = long.Parse(m.Groups[1].Value), sec = long.Parse(m.Groups[2].Value);
                var f = m.Groups[3].Value;
                long frac = f.Length switch { 0 => 0, 1 => long.Parse(f) * 100, 2 => long.Parse(f) * 10, _ => long.Parse(f[..3]) };
                times.Add(min * 60_000 + sec * 1000 + frac);
                rest = rest[m.Length..];
            }
            if (times.Count == 0) continue;
            var content = Clean(rest);
            foreach (var t in times) outList.Add((Math.Max(0, t - offset), content));
        }
        return outList.OrderBy(x => x.Item1).ToList();
    }

    public static string Clean(string s) => Spaces.Replace(WordTimeRegex.Replace(s, ""), " ").Trim();

    static readonly string[] CreditKeys = { "作词", "作詞", "作曲", "编曲", "編曲", "制作人", "製作人", "词：", "曲：", "詞：", "混音", "母带", "母帶",
        "和声", "和聲", "吉他", "贝斯", "鼓：", "录音", "錄音", "监制", "監製", "出品", "OP:", "SP:", "Lyricsby", "Composedby", "Producedby" };

    public static bool IsCredit(string text)
    {
        var t = text.Replace(" ", "");
        if (t.Length > 40) return false;
        return CreditKeys.Any(k => t.StartsWith(k, StringComparison.OrdinalIgnoreCase)) && (t.Contains(':') || t.Contains('：'));
    }

    public static Lyrics? Build(string? lrc, string? translationLrc, string source, string? translationSource = null)
    {
        var main = Parse(lrc).Where(x => !IsCredit(x.Text)).ToList();
        if (main.Count == 0)
        {
            var plain = (lrc ?? "").Replace("\r", "").Split('\n').Select(Clean).Where(s => s.Length > 0 && !MetaRegex.IsMatch(s)).ToList();
            if (plain.Count == 0) return null;
            return new Lyrics(plain.Select(p => new LyricLine(0, p)).ToList(), false, source);
        }
        var trans = Parse(translationLrc).Where(x => !string.IsNullOrWhiteSpace(x.Text) && x.Text != "//").ToList();
        var lines = main.Select(x => new LyricLine(x.Time, x.Text, string.IsNullOrWhiteSpace(x.Text) ? null : FindNear(trans, x.Time))).ToList();
        string? ts = trans.Count > 0 && lines.Any(l => l.Translation != null) ? (translationSource ?? source) : null;
        return new Lyrics(DedupeBlank(lines), true, source, ts);
    }

    static string? FindNear(List<(long Time, string Text)> list, long t)
    {
        if (list.Count == 0) return null;
        int lo = 0, hi = list.Count - 1;
        while (lo < hi) { int mid = (lo + hi) / 2; if (list[mid].Time < t) lo = mid + 1; else hi = mid; }
        (long Time, string Text)? best = null;
        foreach (var i in new[] { lo, lo - 1 })
            if (i >= 0 && i < list.Count && (best == null || Math.Abs(list[i].Time - t) < Math.Abs(best.Value.Time - t))) best = list[i];
        return best != null && Math.Abs(best.Value.Time - t) <= 600 ? best.Value.Text : null;
    }

    static List<LyricLine> DedupeBlank(List<LyricLine> lines)
    {
        var o = new List<LyricLine>();
        foreach (var l in lines)
        {
            if (string.IsNullOrWhiteSpace(l.Text) && (o.Count == 0 || string.IsNullOrWhiteSpace(o[^1].Text))) continue;
            o.Add(l);
        }
        while (o.Count > 0 && string.IsNullOrWhiteSpace(o[^1].Text)) o.RemoveAt(o.Count - 1);
        return o;
    }

    public static int IndexAt(IReadOnlyList<LyricLine> lines, long pos)
    {
        if (lines.Count == 0 || pos < lines[0].TimeMs) return -1;
        int lo = 0, hi = lines.Count - 1;
        while (lo < hi) { int mid = (lo + hi + 1) / 2; if (lines[mid].TimeMs <= pos) lo = mid; else hi = mid - 1; }
        return lo;
    }

    /// <summary>卡拉OK 掃色進度 0~1（以字數估算每句唱多久）。</summary>
    public static double Progress(IReadOnlyList<LyricLine> lines, int index, long pos, long durationMs = 0)
    {
        if (index < 0 || index >= lines.Count) return 0;
        var line = lines[index];
        long next = index + 1 < lines.Count ? lines[index + 1].TimeMs : (durationMs > line.TimeMs ? durationMs : line.TimeMs + 6000);
        long gap = Math.Max(300, next - line.TimeMs);
        long dur = Math.Max(300, Math.Min(gap * 92 / 100, EstimateSingMs(line.Text)));
        return Math.Clamp((double)(pos - line.TimeMs) / dur, 0, 1);
    }

    public static long EstimateSingMs(string text)
    {
        int cjk = 0, words = 0; bool inWord = false;
        foreach (var c in text)
        {
            if (TextUtil.IsCjk(c)) { cjk++; inWord = false; }
            else if (char.IsLetterOrDigit(c)) { if (!inWord) words++; inWord = true; }
            else inWord = false;
        }
        return Math.Max(1200L, cjk * 420L + words * 380L + 500L);
    }
}
