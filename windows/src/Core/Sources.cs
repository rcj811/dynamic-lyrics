using System.Net;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace CloudLyrics.Core;

public static class Http
{
    public const string UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36";

    public static readonly HttpClient Client = new(new HttpClientHandler
    {
        AutomaticDecompression = DecompressionMethods.All,
        AllowAutoRedirect = true,
    })
    { Timeout = TimeSpan.FromSeconds(15) };

    public static string Get(string url, IDictionary<string, string>? headers = null)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        req.Headers.TryAddWithoutValidation("User-Agent", UA);
        if (headers != null) foreach (var (k, v) in headers) req.Headers.TryAddWithoutValidation(k, v);
        using var resp = Client.Send(req);
        if (!resp.IsSuccessStatusCode) throw new IOException($"HTTP {(int)resp.StatusCode}");
        return resp.Content.ReadAsStringAsync().GetAwaiter().GetResult();
    }

    public static string PostForm(string url, IDictionary<string, string> form, IDictionary<string, string>? headers = null)
    {
        using var req = new HttpRequestMessage(HttpMethod.Post, url) { Content = new FormUrlEncodedContent(form) };
        req.Headers.TryAddWithoutValidation("User-Agent", UA);
        if (headers != null) foreach (var (k, v) in headers) req.Headers.TryAddWithoutValidation(k, v);
        using var resp = Client.Send(req);
        if (!resp.IsSuccessStatusCode) throw new IOException($"HTTP {(int)resp.StatusCode}");
        return resp.Content.ReadAsStringAsync().GetAwaiter().GetResult();
    }

    public static string Q(string s) => Uri.EscapeDataString(s);
}

/// <summary>搜尋到的候選歌曲（還沒抓歌詞）。</summary>
public sealed record Candidate(string Source, string Id, string Title, string Artist, long DurationMs, string? InlineSynced = null, string? InlinePlain = null);

public interface ILyricSource
{
    string Name { get; }
    List<Candidate> Search(string title, string artist, long durationMs);
    Lyrics? Fetch(Candidate c);
}

static class J
{
    public static string S(JsonNode? n, string key) => n?[key]?.GetValueKind() switch
    {
        System.Text.Json.JsonValueKind.String => n![key]!.GetValue<string>(),
        System.Text.Json.JsonValueKind.Number => n![key]!.ToJsonString(),
        _ => "",
    };

    public static long L(JsonNode? n, string key)
    {
        var v = n?[key];
        if (v == null || v.GetValueKind() != System.Text.Json.JsonValueKind.Number) return 0;
        return (long)v.GetValue<double>();
    }

    public static bool B(JsonNode? n, string key) => n?[key]?.GetValueKind() == System.Text.Json.JsonValueKind.True;

    public static double D(JsonNode? n, string key)
    {
        var v = n?[key];
        return v != null && v.GetValueKind() == System.Text.Json.JsonValueKind.Number ? v.GetValue<double>() : 0;
    }
}

// ---------------------------------------------------------------- 網易雲

public sealed class NetEase : ILyricSource
{
    public static readonly NetEase Instance = new();
    public string Name => "網易雲";
    static readonly Dictionary<string, string> H = new() { ["Referer"] = "https://music.163.com/", ["Cookie"] = "os=pc; appver=2.9.7" };

    public List<Candidate> Search(string title, string artist, long durationMs) =>
        ParseSearch(Http.PostForm("https://music.163.com/api/search/get/web",
            new Dictionary<string, string> { ["s"] = $"{title} {artist}".Trim(), ["type"] = "1", ["limit"] = "10", ["offset"] = "0" }, H));

    public static List<Candidate> ParseSearch(string body)
    {
        var songs = JsonNode.Parse(body)?["result"]?["songs"] as JsonArray;
        if (songs == null) return new();
        return songs.Select(s =>
        {
            var artists = (s?["artists"] ?? s?["ar"]) as JsonArray;
            var dur = J.L(s, "duration");
            if (dur == 0) dur = J.L(s, "dt");
            return new Candidate("網易雲", J.S(s, "id"), J.S(s, "name"),
                string.Join(" ", artists?.Select(a => J.S(a, "name")) ?? Enumerable.Empty<string>()), dur);
        }).ToList();
    }

    public Lyrics? Fetch(Candidate c) => ParseLyric(Http.Get($"https://music.163.com/api/song/lyric?id={c.Id}&lv=1&kv=1&tv=-1", H));

    public static Lyrics? ParseLyric(string body)
    {
        var j = JsonNode.Parse(body);
        if (J.B(j, "nolyric") || J.B(j, "uncollected")) return null;
        return Lrc.Build(J.S(j?["lrc"], "lyric"), J.S(j?["tlyric"], "lyric"), "網易雲");
    }
}

// ---------------------------------------------------------------- QQ 音樂

public sealed class QQMusic : ILyricSource
{
    public static readonly QQMusic Instance = new();
    public string Name => "QQ音樂";
    static readonly Dictionary<string, string> H = new() { ["Referer"] = "https://y.qq.com/" };

    public List<Candidate> Search(string title, string artist, long durationMs) =>
        ParseSearch(Http.Get($"https://c.y.qq.com/soso/fcgi-bin/client_search_cp?w={Http.Q($"{title} {artist}".Trim())}&format=json&p=1&n=10&cr=1", H));

    static string StripJsonp(string b)
    {
        int s = b.IndexOf('{'), e = b.LastIndexOf('}');
        return s >= 0 && e > s ? b[s..(e + 1)] : b;
    }

    public static List<Candidate> ParseSearch(string body)
    {
        var list = JsonNode.Parse(StripJsonp(body.Trim()))?["data"]?["song"]?["list"] as JsonArray;
        if (list == null) return new();
        return list.Where(s => J.S(s, "songmid").Length > 0).Select(s =>
        {
            var singers = s?["singer"] as JsonArray;
            return new Candidate("QQ音樂", J.S(s, "songmid"), J.S(s, "songname"),
                string.Join(" ", singers?.Select(a => J.S(a, "name")) ?? Enumerable.Empty<string>()), J.L(s, "interval") * 1000);
        }).ToList();
    }

    public Lyrics? Fetch(Candidate c) =>
        ParseLyric(Http.Get($"https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid={c.Id}&format=json&nobase64=1&g_tk=5381", H));

    public static Lyrics? ParseLyric(string body)
    {
        var j = JsonNode.Parse(StripJsonp(body.Trim()));
        return Lrc.Build(Unescape(J.S(j, "lyric")), Unescape(J.S(j, "trans")), "QQ音樂");
    }

    public static string Unescape(string s)
    {
        if (string.IsNullOrEmpty(s)) return s;
        var t = Regex.Replace(s, @"&#(\d+);", m => int.TryParse(m.Groups[1].Value, out var v) ? char.ConvertFromUtf32(v) : m.Value);
        t = Regex.Replace(t, @"&#x([0-9a-fA-F]+);", m => int.TryParse(m.Groups[1].Value, System.Globalization.NumberStyles.HexNumber, null, out var v) ? char.ConvertFromUtf32(v) : m.Value);
        return t.Replace("&quot;", "\"").Replace("&apos;", "'").Replace("&lt;", "<").Replace("&gt;", ">").Replace("&amp;", "&");
    }
}

// ---------------------------------------------------------------- LRCLIB

public sealed class LrcLib : ILyricSource
{
    public static readonly LrcLib Instance = new();
    public string Name => "LRCLIB";
    static readonly Dictionary<string, string> H = new() { ["Lrclib-Client"] = "CloudLyrics-Windows (https://github.com/rcj811/dynamic-lyrics)" };

    public List<Candidate> Search(string title, string artist, long durationMs)
    {
        var url = $"https://lrclib.net/api/search?track_name={Http.Q(title)}" + (artist.Length > 0 ? $"&artist_name={Http.Q(artist)}" : "");
        var list = ParseSearch(Http.Get(url, H));
        if (list.Count == 0) list = ParseSearch(Http.Get($"https://lrclib.net/api/search?q={Http.Q($"{title} {artist}".Trim())}", H));
        return list;
    }

    static string? NonEmpty(JsonNode? n, string k) { var s = J.S(n, k); return string.IsNullOrWhiteSpace(s) || s == "null" ? null : s; }

    public static List<Candidate> ParseSearch(string body)
    {
        if (JsonNode.Parse(body) is not JsonArray arr) return new();
        return arr.Take(15).Select(o => new Candidate("LRCLIB", J.S(o, "id"), J.S(o, "trackName"), J.S(o, "artistName"),
            (long)(J.D(o, "duration") * 1000), NonEmpty(o, "syncedLyrics"), NonEmpty(o, "plainLyrics"))).ToList();
    }

    public Lyrics? Fetch(Candidate c)
    {
        if (c.InlineSynced != null || c.InlinePlain != null) return Lrc.Build(c.InlineSynced ?? c.InlinePlain, null, "LRCLIB");
        var o = JsonNode.Parse(Http.Get($"https://lrclib.net/api/get/{c.Id}", H));
        return Lrc.Build(NonEmpty(o, "syncedLyrics") ?? NonEmpty(o, "plainLyrics"), null, "LRCLIB");
    }
}

// ---------------------------------------------------------------- Google 翻譯

public static class GoogleTranslate
{
    public static List<string?> TranslateLines(IReadOnlyList<string> lines)
    {
        var result = Enumerable.Repeat<string?>(null, lines.Count).ToList();
        var idx = Enumerable.Range(0, lines.Count).Where(i => !string.IsNullOrWhiteSpace(lines[i])).ToList();
        int start = 0;
        while (start < idx.Count)
        {
            int end = start, len = 0;
            while (end < idx.Count && len + lines[idx[end]].Length < 3500) { len += lines[idx[end]].Length + 1; end++; }
            if (end == start) end = start + 1;
            var batch = idx.GetRange(start, end - start);
            var res = Translate(string.Join("\n", batch.Select(i => lines[i].Replace("\n", " "))));
            var parts = res?.Split('\n');
            if (parts != null && parts.Length == batch.Count)
                for (int k = 0; k < batch.Count; k++) result[batch[k]] = parts[k].Trim() is { Length: > 0 } p ? p : null;
            else
                foreach (var i in batch) result[i] = Translate(lines[i])?.Trim();
            start = end;
        }
        return result;
    }

    public static string? Translate(string text)
    {
        try
        {
            return Parse(Http.PostForm("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=zh-TW&dt=t",
                new Dictionary<string, string> { ["q"] = text }));
        }
        catch { return null; }
    }

    public static string? Parse(string body)
    {
        if (JsonNode.Parse(body) is not JsonArray root || root.Count == 0 || root[0] is not JsonArray segs) return null;
        return string.Concat(segs.Select(s => s is JsonArray a && a.Count > 0 && a[0] != null ? a[0]!.GetValue<string>() : ""));
    }
}
