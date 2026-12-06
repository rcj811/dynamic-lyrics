namespace CloudLyrics.Core;

public sealed record Scored(Candidate C, double Score);

/// <summary>抓到歌詞的候選（自動挑選與「換歌詞」清單共用）。</summary>
public sealed record Preview(Scored S, Lyrics? Lyrics)
{
    public string Script => Lyrics == null ? "" : TextUtil.ScriptLabel(Lyrics.PlainText);
    public bool Romanized => Lyrics != null && TextUtil.IsRomanized(Lyrics.PlainText);
}

/// <summary>
/// 找歌詞：同時查 網易雲 / QQ音樂 / LRCLIB → 依歌名、歌手、長度打分 →
/// 抓分數接近的幾份比較品質（同步、中文翻譯、原文優於羅馬拼音）→ 補翻譯 → 轉台灣正體。
/// </summary>
public sealed class LyricsFinder
{
    public const double Accept = 0.55;

    readonly IReadOnlyList<ILyricSource> sources;
    readonly ZhConverter? zh;
    readonly Func<IReadOnlyList<string>, List<string?>>? translator;
    readonly Action<string> log;

    public LyricsFinder(IReadOnlyList<ILyricSource>? sources = null, ZhConverter? zh = null,
        Func<IReadOnlyList<string>, List<string?>>? translator = null, bool useGoogle = true, Action<string>? log = null)
    {
        this.sources = sources ?? new ILyricSource[] { NetEase.Instance, QQMusic.Instance, LrcLib.Instance };
        this.zh = zh;
        this.translator = translator ?? (useGoogle ? new Func<IReadOnlyList<string>, List<string?>>(GoogleTranslate.TranslateLines) : null);
        this.log = log ?? (_ => { });
    }

    string Conv(string s) => zh?.ToTw(s) ?? s;

    public List<Scored> SearchAll(string title, string artist, long durationMs)
    {
        var tasks = sources.Select(s => Task.Run(() =>
        {
            try { return s.Search(title, artist, durationMs); }
            catch (Exception e) { log($"{s.Name} 搜尋失敗：{e.Message}"); return new List<Candidate>(); }
        })).ToArray();
        Task.WaitAll(tasks, TimeSpan.FromSeconds(20));
        return tasks.Where(t => t.IsCompletedSuccessfully).SelectMany(t => t.Result)
            .Select(c => new Scored(c, Score(c, title, artist, durationMs, Conv)))
            .OrderByDescending(x => x.Score).ToList();
    }

    public Lyrics? Find(string rawTitle, string rawArtist, long durationMs)
    {
        var q = TextUtil.CleanQuery(rawTitle, rawArtist);
        log($"搜尋歌詞：「{q.Title}」/「{q.Artist}」 長度 {durationMs / 1000}s");
        var cjkTitle = TextUtil.PreferCjk(q.Title);
        var cjkArtist = TextUtil.PreferCjk(q.Artist);
        var tries = new List<(string, string)> { (cjkTitle, cjkArtist), (q.Title, q.Artist), (cjkTitle, "") }.Distinct().ToList();
        var ranked = new List<Scored>();
        foreach (var (t, a) in tries)
        {
            ranked = ranked.Concat(SearchAll(t, a, durationMs))
                .Select(x => new Scored(x.C, Math.Max(Score(x.C, q.Title, q.Artist, durationMs, Conv), Score(x.C, cjkTitle, cjkArtist, durationMs, Conv))))
                .GroupBy(x => x.C.Source + "|" + x.C.Id).Select(g => g.First())
                .OrderByDescending(x => x.Score).ToList();
            if (ranked.Any(x => x.Score >= Accept + 0.2)) break;
        }
        foreach (var x in ranked.Take(6)) log($"  候選 {x.Score:F2} [{x.C.Source}] {x.C.Title} - {x.C.Artist} ({x.C.DurationMs / 1000}s)");
        return Pick(ranked);
    }

    Lyrics? FetchFor(Candidate c) => sources.FirstOrDefault(s => s.Name == c.Source)?.Fetch(c);

    public List<Preview> FetchMany(IReadOnlyList<Scored> list, int max)
    {
        var take = list.Take(max).ToList();
        var tasks = take.Select(sc => Task.Run(() =>
        {
            try { return FetchFor(sc.C); }
            catch (Exception e) { log($"  抓取失敗 {sc.C.Source}：{e.Message}"); return null; }
        })).ToArray();
        try { Task.WaitAll(tasks, TimeSpan.FromSeconds(25)); } catch { }
        return take.Select((sc, i) => new Preview(sc, tasks[i].IsCompletedSuccessfully ? tasks[i].Result : null)).ToList();
    }

    static double Quality(Preview p)
    {
        if (p.Lyrics == null) return -100;
        var q = p.S.Score * 3;
        if (p.Lyrics.Synced) q += 3;
        if (p.Lyrics.HasTranslation) q += 1.5;
        if (p.Romanized) q -= 2.5;
        return q;
    }

    public Lyrics? Pick(IReadOnlyList<Scored> ranked)
    {
        var good = ranked.Where(x => x.Score >= Accept).ToList();
        if (good.Count == 0) return null;
        var top = good[0].Score;
        var previews = FetchMany(good.Where(x => x.Score >= top - 0.25).ToList(), 8).Where(p => p.Lyrics != null).ToList();
        foreach (var p in previews) log($"  品質 {Quality(p):F2} [{p.S.C.Source}] {p.S.C.Title} 同步={p.Lyrics!.Synced} 翻譯={p.Lyrics.HasTranslation} 文字={p.Script}");
        var best = previews.OrderByDescending(Quality).FirstOrDefault();
        if (best == null) return null;
        return Finish(best.Lyrics!, previews.Where(p => !ReferenceEquals(p, best)).Select(p => p.Lyrics!).ToList());
    }

    /// <summary>補翻譯＋轉繁體。</summary>
    public Lyrics Finish(Lyrics lyrics, IReadOnlyList<Lyrics>? others = null)
    {
        var result = lyrics;
        if (TextUtil.NeedsTranslation(result) && !result.HasTranslation)
        {
            if (TextUtil.IsRomanized(result.PlainText)) log("  這是羅馬拼音歌詞，不做機器翻譯");
            else result = BorrowTranslation(result, others ?? Array.Empty<Lyrics>()) ?? MachineTranslate(result);
        }
        return ToTraditional(result);
    }

    /// <summary>「換歌詞」清單：所有來源的候選都抓好歌詞。</summary>
    public List<Preview> PreviewAll(string title, string artist, long durationMs)
    {
        var ranked = SearchAll(title, artist, durationMs);
        var alt = TextUtil.PreferCjk(title);
        if (alt != title) ranked = ranked.Concat(SearchAll(alt, TextUtil.PreferCjk(artist), durationMs)).ToList();
        var all = ranked.GroupBy(x => x.C.Source + "|" + x.C.Id).Select(g => g.First()).OrderByDescending(x => x.Score);
        var limited = all.GroupBy(x => x.C.Source).SelectMany(g => g.Take(8)).OrderByDescending(x => x.Score).ToList();
        return FetchMany(limited, 24);
    }

    Lyrics? BorrowTranslation(Lyrics baseL, IReadOnlyList<Lyrics> others)
    {
        if (!baseL.Synced) return null;
        foreach (var l in others)
        {
            if (!l.HasTranslation || !l.Synced) continue;
            var trans = l.Lines.Where(x => !string.IsNullOrWhiteSpace(x.Translation)).ToList();
            int hit = 0;
            var merged = baseL.Lines.Select(line =>
            {
                if (string.IsNullOrWhiteSpace(line.Text)) return line;
                var near = trans.OrderBy(x => Math.Abs(x.TimeMs - line.TimeMs)).FirstOrDefault();
                if (near != null && Math.Abs(near.TimeMs - line.TimeMs) <= 1500 && TextUtil.Similarity(near.Text, line.Text) >= 0.5)
                { hit++; return line with { Translation = near.Translation }; }
                return line;
            }).ToList();
            int textLines = baseL.Lines.Count(x => !string.IsNullOrWhiteSpace(x.Text));
            log($"  {l.Source} 翻譯對上 {hit}/{textLines} 行");
            if (textLines > 0 && hit * 10 >= textLines * 6) return baseL with { Lines = merged, TranslationSource = l.Source };
        }
        return null;
    }

    Lyrics MachineTranslate(Lyrics l)
    {
        if (translator == null) return l;
        try
        {
            var res = translator(l.Lines.Select(x => x.Text).ToList());
            if (res.All(x => x == null)) return l;
            log("  使用 Google 翻譯");
            return l with
            {
                Lines = l.Lines.Select((line, i) =>
                {
                    var t = i < res.Count ? res[i] : null;
                    return line with { Translation = !string.IsNullOrWhiteSpace(t) && t != line.Text ? t : null };
                }).ToList(),
                TranslationSource = "Google 翻譯",
            };
        }
        catch (Exception e) { log($"  翻譯失敗：{e.Message}"); return l; }
    }

    Lyrics ToTraditional(Lyrics l)
    {
        if (zh == null) return l;
        var isZh = !TextUtil.NeedsTranslation(l);
        return l with
        {
            Lines = l.Lines.Select(x => x with
            {
                Text = isZh ? zh.ToTw(x.Text) : x.Text,
                Translation = x.Translation == null ? null : zh.ToTw(x.Translation),
            }).ToList(),
        };
    }

    public static double Score(Candidate c, string title, string artist, long durationMs, Func<string, string>? conv = null)
    {
        conv ??= s => s;
        var t = TextUtil.Similarity(conv(c.Title), conv(title));
        var a = string.IsNullOrWhiteSpace(artist) ? 0.5 : TextUtil.Similarity(conv(c.Artist), conv(artist));
        var s = t * 0.6 + a * 0.3;
        if (durationMs > 0 && c.DurationMs > 0)
        {
            var diff = Math.Abs(c.DurationMs - durationMs);
            s += diff <= 3000 ? 0.15 : diff <= 8000 ? 0.08 : diff <= 20000 ? 0 : -0.25;
        }
        else s += 0.05;
        if (c.InlineSynced != null) s += 0.02;
        return s;
    }
}
