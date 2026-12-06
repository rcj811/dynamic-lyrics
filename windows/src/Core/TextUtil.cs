using System.Text;
using System.Text.RegularExpressions;

namespace CloudLyrics.Core;

public enum Lang { Chinese, Japanese, Korean, Other }

public sealed record Query(string Title, string Artist);

/// <summary>語言判斷、標題清理、字串相似度、羅馬拼音偵測。</summary>
public static class TextUtil
{
    const string CjkClass = @"㐀-䶿一-鿿぀-ゟ゠-ヿ가-힯";

    static bool IsHan(char c) => (c >= '一' && c <= '鿿') || (c >= '㐀' && c <= '䶿');
    static bool IsKana(char c) => c >= '぀' && c <= 'ヿ';
    static bool IsHangul(char c) => (c >= '가' && c <= '힯') || (c >= 'ᄀ' && c <= 'ᇿ') || (c >= '㄰' && c <= '㆏');
    public static bool IsCjk(char c) => IsHan(c) || IsKana(c) || (c >= '가' && c <= '힯');

    public static Lang Detect(string text)
    {
        int han = 0, kana = 0, hangul = 0, latin = 0;
        foreach (var c in text)
        {
            if (IsHan(c)) han++;
            else if (IsKana(c)) kana++;
            else if (IsHangul(c)) hangul++;
            else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) latin++;
        }
        int total = han + kana + hangul + latin;
        if (total == 0) return Lang.Other;
        if (kana >= 3 && kana * 20 >= total) return Lang.Japanese;
        if (hangul >= 3 && hangul * 5 >= total) return Lang.Korean;
        if (han * 10 >= total * 3) return Lang.Chinese;
        return Lang.Other;
    }

    public static bool NeedsTranslation(Lyrics l) => Detect(l.PlainText) != Lang.Chinese;

    // ---------------- 羅馬拼音 ----------------

    const string KoSyllable = "(?:kk|tt|pp|ss|jj|ch|g|n|d|r|l|m|b|s|j|k|t|p|h)?(?:yae|yeo|wae|ae|ya|eo|ye|wa|oe|yo|wo|we|wi|yu|eu|ui|a|e|o|u|i)(?:ng|k|n|t|l|m|p|g|d|b|s|r)?";
    const string JaSyllable = "(?:kk|ss|tt|pp|ky|gy|sh|ch|ts|ny|hy|my|ry|by|py|k|s|t|n|h|f|m|y|r|w|g|z|j|d|b|p)?(?:a|i|u|e|o)n?";
    static readonly Regex KoWord = new($"^(?:{KoSyllable})+$", RegexOptions.Compiled);
    static readonly Regex JaWord = new($"^(?:{JaSyllable})+$", RegexOptions.Compiled);
    static readonly HashSet<string> CommonEnglish = new()
    {
        "i", "a", "the", "you", "me", "my", "to", "and", "is", "it", "in", "on", "of", "we", "be", "so", "no", "go", "oh", "baby",
        "love", "yeah", "na", "la", "ooh", "uh", "hey", "do", "up", "all", "for", "your", "that", "this", "with", "know", "just",
    };

    /// <summary>是不是「用英文字母拼的韓文 / 日文」。</summary>
    public static bool IsRomanized(string text)
    {
        var words = Regex.Matches(text, "[A-Za-z']+").Select(m => m.Value.ToLowerInvariant().Replace("'", "")).Where(w => w.Length > 0).ToList();
        if (words.Count < 15) return false;
        if (Detect(text) != Lang.Other) return false;
        var content = words.Where(w => !CommonEnglish.Contains(w)).ToList();
        if (content.Count < 10) return false;
        int ko = content.Count(w => KoWord.IsMatch(w));
        int ja = content.Count(w => JaWord.IsMatch(w));
        return Math.Max(ko, ja) * 100 >= content.Count * 72;
    }

    public static string ScriptLabel(string text) => Detect(text) switch
    {
        Lang.Chinese => "中文",
        Lang.Japanese => "日文",
        Lang.Korean => "韓文",
        _ => IsRomanized(text) ? "羅馬拼音" : "英文/其他",
    };

    // ---------------- 標題清理 ----------------

    static readonly string[] JunkWords =
    {
        "official music video", "official video", "official mv", "official audio", "official lyric video", "official lyrics video",
        "lyric video", "lyrics video", "music video", "visualizer", "official", "lyrics", "lyric", "audio", "mv", "m/v", "hd", "hq", "4k",
        "remastered", "remaster", "live", "官方完整版", "官方版", "官方", "完整版", "高音質", "動態歌詞", "动态歌词", "歌詞版", "歌词版",
        "歌詞", "歌词", "中文字幕", "中字", "字幕", "pinyin", "lyrics/pinyin", "karaoke", "伴奏", "純享版", "纯享版",
    };

    /// <summary>把影片 / 播放器標題整理成可搜尋的歌名、歌手。</summary>
    public static Query CleanQuery(string rawTitle, string rawArtist)
    {
        var title = rawTitle.Trim();
        var artist = rawArtist.Trim();
        if (artist.EndsWith(" - Topic")) artist = artist[..^8];
        artist = Regex.Replace(artist, @"\s*(official|vevo|官方頻道|官方频道|channel)\s*$", "", RegexOptions.IgnoreCase);
        artist = Regex.Replace(artist, @"vevo$", "", RegexOptions.IgnoreCase).Trim();

        var bracket = Regex.Matches(title, @"[【《「『]([^】》」』]+)[】》」』]").Select(m => m.Groups[1].Value.Trim()).FirstOrDefault(i => !IsJunk(i));
        if (bracket != null)
        {
            var outside = Regex.Replace(title, @"[【《「『][^】》」』]*[】》」』]", " ");
            var outsideClean = StripJunk(outside).Trim(' ', '-', '|', '/', '_');
            title = bracket;
            if (outsideClean.Length > 0 && (artist.Length == 0 || ContainsLoose(artist, outsideClean))) artist = outsideClean;
        }
        else
        {
            title = StripJunk(title);
            var parts = Regex.Split(title, @"\s+[-–—|｜]\s+").Select(p => p.Trim()).Where(p => p.Length > 0).ToList();
            if (parts.Count >= 2)
            {
                var a = parts[0];
                var t = string.Join(" ", parts.Skip(1));
                if (artist.Length == 0 || Similarity(a, artist) >= 0.3 || ContainsLoose(artist, a) || ContainsLoose(a, artist)) { artist = a; title = t; }
                else if (Similarity(t, artist) >= 0.3 || ContainsLoose(t, artist)) title = a;
                else { artist = a; title = t; }
            }
        }
        title = Regex.Replace(StripJunk(title), @"\s*[(\[（]?\s*\b(feat\.?|ft\.?|featuring)\s+[^)\]）]*[)\]）]?", "", RegexOptions.IgnoreCase)
            .Trim(' ', '-', '|', '"', '\'', '“', '”');
        artist = Regex.Replace(artist, @"\s+(feat\.?|ft\.?|featuring|&|x|×)\s+.*$", "", RegexOptions.IgnoreCase);
        artist = Regex.Replace(artist, @"\s*[,、/／]\s*.*$", "").Trim();
        return new Query(title.Length == 0 ? rawTitle.Trim() : title, artist);
    }

    /// <summary>「歌名 English Name」→ 只留中日韓文部分。</summary>
    public static string PreferCjk(string s)
    {
        var m = Regex.Match(s.Trim(), $@"^([{CjkClass}][{CjkClass}0-9 ・·]*?)\s+[A-Za-z][A-Za-z0-9 '’.&!?-]*$");
        return m.Success ? m.Groups[1].Value.Trim() : s;
    }

    static bool IsJunk(string s) => StripJunk(s.ToLowerInvariant().Trim()).Trim().Length == 0;

    static string StripJunk(string s)
    {
        var t = Regex.Replace(s, @"[(\[（【《「]([^)\]）】》」]*)[)\]）】》」]", m =>
        {
            var x = m.Groups[1].Value.ToLowerInvariant();
            foreach (var w in JunkWords) x = x.Replace(w, " ");
            return Regex.Replace(x, @"[\s\-_/|.:：,，·0-9]", "").Length == 0 ? " " : m.Value;
        });
        foreach (var w in JunkWords.Where(w => w.Length >= 4 || w.Any(c => c > 127)))
        {
            var ascii = w.All(c => c < 128);
            t = Regex.Replace(t, (ascii ? @"\b" : "") + Regex.Escape(w) + (ascii ? @"\b" : ""), " ", RegexOptions.IgnoreCase);
        }
        t = Regex.Replace(t, @"\b(mv|hd|4k|hq)\b", " ", RegexOptions.IgnoreCase);
        return Regex.Replace(t, @"\s+", " ").Trim(' ', '-', '|', '｜', '/', '_', ':');
    }

    // ---------------- 相似度 ----------------

    public static string Normalize(string s)
    {
        var n = s.ToLowerInvariant().Normalize(NormalizationForm.FormKC);
        n = Regex.Replace(n, @"[(\[（【].*?[)\]）】]", " ");
        var sb = new StringBuilder(n.Length);
        foreach (var c in n) if (char.IsLetterOrDigit(c)) sb.Append(c);
        return sb.ToString();
    }

    static bool ContainsLoose(string a, string b)
    {
        var x = Normalize(a); var y = Normalize(b);
        return x.Length > 0 && y.Length > 0 && (x.Contains(y) || y.Contains(x));
    }

    /// <summary>0~1，雙字元組 Dice 係數。</summary>
    public static double Similarity(string a, string b)
    {
        var x = Normalize(a); var y = Normalize(b);
        if (x.Length == 0 || y.Length == 0) return 0;
        if (x == y) return 1;
        if (x.Contains(y) || y.Contains(x)) return 0.85;
        if (x.Length < 2 || y.Length < 2) return 0;
        var bx = new Dictionary<string, int>();
        for (int i = 0; i < x.Length - 1; i++) { var g = x.Substring(i, 2); bx[g] = bx.GetValueOrDefault(g) + 1; }
        int inter = 0;
        for (int i = 0; i < y.Length - 1; i++)
        {
            var g = y.Substring(i, 2);
            if (bx.TryGetValue(g, out var c) && c > 0) { inter++; bx[g] = c - 1; }
        }
        return 2.0 * inter / (x.Length - 1 + y.Length - 1);
    }
}

/// <summary>簡體 → 台灣正體（最長詞優先）。</summary>
public sealed class ZhConverter
{
    readonly Dictionary<string, string> dict;
    readonly int maxLen;

    public ZhConverter(IDictionary<string, string> map)
    {
        dict = new Dictionary<string, string>(map);
        maxLen = map.Count == 0 ? 1 : map.Keys.Max(k => k.Length);
    }

    public string ToTw(string s)
    {
        if (string.IsNullOrEmpty(s)) return s;
        var sb = new StringBuilder(s.Length);
        int i = 0;
        while (i < s.Length)
        {
            bool matched = false;
            for (int len = Math.Min(maxLen, s.Length - i); len > 0; len--)
            {
                if (dict.TryGetValue(s.Substring(i, len), out var v)) { sb.Append(v); i += len; matched = true; break; }
            }
            if (!matched) { sb.Append(s[i]); i++; }
        }
        return sb.ToString();
    }

    public static ZhConverter Load(Stream input)
    {
        var map = new Dictionary<string, string>(20000);
        using var r = new StreamReader(input, Encoding.UTF8);
        string? line;
        while ((line = r.ReadLine()) != null)
        {
            var tab = line.IndexOf('\t');
            if (tab > 0) map[line[..tab]] = line[(tab + 1)..];
        }
        return new ZhConverter(map);
    }

    /// <summary>讀取內嵌在程式裡的字典。</summary>
    public static ZhConverter LoadEmbedded()
    {
        using var s = typeof(ZhConverter).Assembly.GetManifestResourceStream("s2tw.txt") ?? throw new InvalidOperationException("找不到簡繁字典");
        return Load(s);
    }
}
