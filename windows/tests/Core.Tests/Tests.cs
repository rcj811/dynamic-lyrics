using CloudLyrics.Core;
using Xunit;
using Xunit.Abstractions;

namespace CloudLyrics.Tests;

// 全部使用自己編的假資料，不含任何真實歌詞

public class LrcTests
{
    [Fact] public void ParsesTimestamps()
    {
        var p = Lrc.Parse("[ti:測試歌名]\n[00:12.34]測試歌詞第一行\n[01:02.5]測試歌詞第二行\n[00:05]前奏");
        Assert.Equal(3, p.Count);
        Assert.Equal(5000, p[0].Time);
        Assert.Equal(12340, p[1].Time);
        Assert.Equal("測試歌詞第一行", p[1].Text);
        Assert.Equal(62500, p[2].Time);
    }

    [Fact] public void MultipleTagsOffsetAndWordTags()
    {
        var p = Lrc.Parse("[00:10.00][00:40.000]副歌");
        Assert.Equal(new[] { 10000L, 40000L }, p.Select(x => x.Time));
        var q = Lrc.Parse("[offset:500]\n[00:10.00]<00:10.00>Mock <00:10.50>word");
        Assert.Equal(9500, q[0].Time);
        Assert.Equal("Mock word", q[0].Text);
    }

    [Fact] public void BuildMergesTranslationAndSkipsCredits()
    {
        var l = Lrc.Build("[00:00.00]作词 : 某人\n[00:01.00]作曲 : 某人\n[00:10.00]Mock A\n[00:15.00]Mock B\n[00:20.00]\n[00:21.00]\n[00:30.00]End",
            "[00:10.10]模擬甲\n[00:15.00]模擬乙\n[00:30.00]//", "網易雲")!;
        Assert.True(l.Synced);
        Assert.Equal(new[] { "Mock A", "Mock B", "", "End" }, l.Lines.Select(x => x.Text));
        Assert.Equal("模擬甲", l.Lines[0].Translation);
        Assert.Null(l.Lines[3].Translation);
    }

    [Fact] public void IndexAndProgress()
    {
        var lines = new List<LyricLine> { new(1000, "一二三四"), new(5000, "abc def"), new(9000, "end") };
        Assert.Equal(-1, Lrc.IndexAt(lines, 500));
        Assert.Equal(0, Lrc.IndexAt(lines, 4999));
        Assert.Equal(1, Lrc.IndexAt(lines, 5000));
        Assert.Equal(1.0, Lrc.Progress(lines, 0, 4900), 3);
        var mid = Lrc.Progress(lines, 0, 2000);
        Assert.InRange(mid, 0.2, 0.8);
    }
}

public class TextTests
{
    [Fact] public void CleansTitles()
    {
        var r = TextUtil.CleanQuery("Mock Artist - Mock Song (Official Video) (4K Remaster)", "Mock Artist");
        Assert.Equal("Mock Song", r.Title);
        Assert.Equal("Mock Artist", r.Artist);
        Assert.Equal("測試歌", TextUtil.CleanQuery("測試歌手【測試歌】Official MV", "測試歌手").Title);
        Assert.Equal("Mock Artist", TextUtil.CleanQuery("Mock Song", "Mock Artist - Topic").Artist);
        Assert.Equal("Mock Song", TextUtil.CleanQuery("Mock Song (feat. Someone) [Lyrics]", "X").Title);
        Assert.Equal("測試歌", TextUtil.PreferCjk("測試歌 Mock Name"));
    }

    [Fact] public void DetectsLanguage()
    {
        Assert.Equal(Lang.Chinese, TextUtil.Detect("這是第一行測試文字 這是第二行測試文字 oh yeah"));
        Assert.Equal(Lang.Japanese, TextUtil.Detect("これはテスト用の文章です ひらがなとカタカナ"));
        Assert.Equal(Lang.Korean, TextUtil.Detect("이것은 테스트 문장입니다 가짜 데이터"));
        Assert.Equal(Lang.Other, TextUtil.Detect("this is a mock english line for tests"));
    }

    static string MockRomanized(int n)
    {
        var syl = new[] { "ga", "na", "da", "ra", "ma", "ba", "sa", "ja", "ha", "ki", "ni", "di", "ri", "mi", "bi", "si", "ji", "hi", "geo", "neo", "deo" };
        return string.Join(" ", Enumerable.Range(0, n).Select(i => syl[i % syl.Length] + syl[(i * 7 + 3) % syl.Length] + (i % 3 == 0 ? "yo" : "")));
    }

    [Fact] public void RomanizedDetection()
    {
        Assert.True(TextUtil.IsRomanized(MockRomanized(40)));
        Assert.Equal("羅馬拼音", TextUtil.ScriptLabel(MockRomanized(40)));
        var eng = string.Join(" ", Enumerable.Range(0, 10).Select(i => $"mock english sentence number {i} for testing only"));
        Assert.False(TextUtil.IsRomanized(eng));
        Assert.Equal("韓文", TextUtil.ScriptLabel("이것은 테스트 문장입니다 가짜 데이터"));
    }

    [Fact] public void Similarity()
    {
        Assert.Equal(1.0, TextUtil.Similarity("Mock Song", "mock song"), 3);
        Assert.True(TextUtil.Similarity("測試歌手", "測試歌手 Mock") >= 0.8);
        Assert.True(TextUtil.Similarity("Hello", "Goodbye") < 0.3);
    }

    [Fact] public void ZhConvert()
    {
        var z = new CloudLyrics.Core.ZhConverter(new Dictionary<string, string> { ["软"] = "軟", ["软件"] = "軟體", ["说"] = "說", ["后"] = "後", ["皇后"] = "皇后" });
        Assert.Equal("軟體說", z.ToTw("软件说"));
        Assert.Equal("皇后之後", z.ToTw("皇后之后"));
        var real = CloudLyrics.Core.ZhConverter.LoadEmbedded();
        Assert.Equal("這是測試說明", real.ToTw("这是测试说明"));
    }
}

public class ParserTests
{
    [Fact] public void NetEase()
    {
        var c = CloudLyrics.Core.NetEase.ParseSearch("""{"result":{"songs":[{"id":101,"name":"测试歌","artists":[{"name":"测试歌手"}],"duration":200000}]},"code":200}""");
        Assert.Equal("101", c[0].Id);
        Assert.Equal(200000, c[0].DurationMs);
        var l = CloudLyrics.Core.NetEase.ParseLyric("""{"lrc":{"lyric":"[00:29.35]测试歌词一\n[00:33.00]测试歌词二\n"},"tlyric":{"lyric":""},"code":200}""")!;
        Assert.Equal(2, l.Lines.Count);
    }

    [Fact] public void QQ()
    {
        var c = QQMusic.ParseSearch("""callback({"data":{"song":{"list":[{"songmid":"MOCK01","songname":"测试歌","singer":[{"name":"测试歌手"}],"interval":200}]}}})""");
        Assert.Equal("MOCK01", c[0].Id);
        Assert.Equal(200000, c[0].DurationMs);
        var l = QQMusic.ParseLyric("""MusicJsonCallback({"retcode":0,"lyric":"[00&#58;29&#46;35]Mock line one&#10;[00&#58;33&#46;00]Mock line two","trans":"[00&#58;29&#46;35]模擬翻譯一&#10;[00&#58;33&#46;00]模擬翻譯二"})""")!;
        Assert.Equal("Mock line one", l.Lines[0].Text);
        Assert.Equal("模擬翻譯一", l.Lines[0].Translation);
    }

    [Fact] public void LrcLibAndGoogle()
    {
        var c = LrcLib.ParseSearch("""[{"id":1,"trackName":"Mock Song","artistName":"Mock Artist","duration":233.7,"syncedLyrics":"[00:09.00]Mock synced line","plainLyrics":"Mock plain"}]""");
        Assert.Equal(233700, c[0].DurationMs);
        Assert.True(LrcLib.Instance.Fetch(c[0])!.Synced);
        Assert.Equal("模擬甲\n模擬乙", GoogleTranslate.Parse("""[[["模擬甲\n","Mock A\n",null,null,10],["模擬乙","Mock B",null,null,10]],null,"en"]"""));
    }
}

public class FinderTests
{
    sealed class Fake : ILyricSource
    {
        public string Name { get; }
        readonly List<Candidate> cands; readonly Dictionary<string, Lyrics?> lyrics;
        public Fake(string name, List<Candidate> c, Dictionary<string, Lyrics?>? l = null) { Name = name; cands = c; lyrics = l ?? new(); }
        public List<Candidate> Search(string t, string a, long d) => cands;
        public Lyrics? Fetch(Candidate c) => lyrics.TryGetValue(c.Id, out var l) ? l : (c.InlineSynced != null ? Lrc.Build(c.InlineSynced, null, Name) : null);
    }

    const string LrcEn = "[00:10.00]Mock line one\n[00:15.00]Mock line two\n[00:20.00]Mock line three";

    [Fact] public void BorrowsHumanTranslation()
    {
        var a = new Fake("LRCLIB", new() { new("LRCLIB", "a", "Mock Song", "Mock Artist", 200_000, LrcEn) });
        var b = new Fake("網易雲", new() { new("網易雲", "n", "Mock Song", "Mock Artist", 201_000) },
            new() { ["n"] = Lrc.Build(LrcEn.Replace("[00:10.00]", "[00:10.30]"), "[00:10.30]模擬翻譯一\n[00:15.00]模擬翻譯二\n[00:20.00]模擬翻譯三", "網易雲") });
        var l = new LyricsFinder(new ILyricSource[] { a, b }, useGoogle: false).Find("Mock Artist - Mock Song (Official Video)", "Mock Artist", 200_000)!;
        Assert.Equal("模擬翻譯二", l.Lines[1].Translation);
    }

    [Fact] public void MachineTranslationFallback()
    {
        var a = new Fake("LRCLIB", new() { new("LRCLIB", "a", "Mock Song", "Mock Artist", 200_000, LrcEn) });
        var l = new LyricsFinder(new ILyricSource[] { a }, translator: x => x.Select(s => (string?)("譯:" + s)).ToList()).Find("Mock Song", "Mock Artist", 200_000)!;
        Assert.Equal("譯:Mock line one", l.Lines[0].Translation);
        Assert.Equal("Google 翻譯", l.TranslationSource);
    }

    [Fact] public void RejectsWrongDuration()
    {
        var a = new Fake("LRCLIB", new() { new("LRCLIB", "a", "Other", "Nobody", 90_000, LrcEn) });
        Assert.Null(new LyricsFinder(new ILyricSource[] { a }, useGoogle: false).Find("Mock Song", "Mock Artist", 200_000));
    }

    static string MockRomanizedLrc()
    {
        var syl = new[] { "ga", "na", "da", "ra", "ma", "ba", "sa", "ja", "ha", "ki", "ni", "di" };
        return string.Join("\n", Enumerable.Range(0, 24).Select(i =>
            $"[{i / 6:00}:{i % 6 * 10:00}.00]{syl[i % 12]}{syl[(i * 5 + 1) % 12]} {syl[(i * 7 + 2) % 12]}yo {syl[(i + 4) % 12]}{syl[i % 12]}"));
    }

    [Fact] public void PrefersNativeOverRomanized_AndNoMachineTranslation()
    {
        var native = Lrc.Build(string.Join("\n", Enumerable.Range(0, 24).Select(i => $"[{i / 6:00}:{i % 6 * 10:00}.00]이것은 가짜 가사 {i}")), null, "QQ音樂")!;
        var roman = Lrc.Build(MockRomanizedLrc(), null, "LRCLIB")!;
        var a = new Fake("LRCLIB", new() { new("LRCLIB", "r", "Mock Song", "Mock Artist", 200_000) }, new() { ["r"] = roman });
        var b = new Fake("QQ音樂", new() { new("QQ音樂", "k", "Mock Song", "Mock Artist", 200_000) }, new() { ["k"] = native });
        Assert.Equal("QQ音樂", new LyricsFinder(new ILyricSource[] { a, b }, translator: x => x.Select(_ => (string?)"譯").ToList()).Find("Mock Song", "Mock Artist", 200_000)!.Source);
        int calls = 0;
        var only = new LyricsFinder(new ILyricSource[] { a }, translator: x => { calls++; return x.Select(_ => (string?)"譯").ToList(); }).Find("Mock Song", "Mock Artist", 200_000)!;
        Assert.Equal(0, calls);
        Assert.False(only.HasTranslation);
    }

    [Fact] public void ConvertsChineseToTraditional()
    {
        var b = new Fake("網易雲", new() { new("網易雲", "n", "测试歌", "测试歌手", 200_000) },
            new() { ["n"] = Lrc.Build("[00:29.35]测试歌词一\n[00:33.00]测试歌词二", null, "網易雲") });
        var f = new LyricsFinder(new ILyricSource[] { b }, zh: CloudLyrics.Core.ZhConverter.LoadEmbedded(), translator: _ => throw new Exception("中文歌不該翻譯"));
        Assert.Equal("測試歌詞一", f.Find("測試歌手【測試歌】Official MV", "測試歌手", 200_500)!.Lines[0].Text);
    }

    [Fact] public void PreviewAllListsEverySource()
    {
        var a = new Fake("LRCLIB", new() { new("LRCLIB", "1", "Mock Song", "Mock Artist", 200_000, LrcEn) });
        var b = new Fake("網易雲", new() { new("網易雲", "2", "Mock Song", "Mock Artist", 200_000) }, new() { ["2"] = Lrc.Build(LrcEn, "[00:10.00]模擬翻譯一", "網易雲") });
        var c = new Fake("QQ音樂", new() { new("QQ音樂", "3", "Mock Song", "Mock Artist", 200_000) }, new() { ["3"] = null });
        var all = new LyricsFinder(new ILyricSource[] { a, b, c }, useGoogle: false).PreviewAll("Mock Song", "Mock Artist", 200_000);
        Assert.Equal(new HashSet<string> { "LRCLIB", "網易雲", "QQ音樂" }, all.Select(x => x.S.C.Source).ToHashSet());
        Assert.Null(all.First(x => x.S.C.Source == "QQ音樂").Lyrics);
    }
}

/// <summary>真實連線測試（設 LIVE=1 才跑）；只印來源與行數，不印歌詞內容。</summary>
public class LiveTests
{
    readonly ITestOutputHelper o;
    public LiveTests(ITestOutputHelper o) => this.o = o;

    [Fact] public void EndToEnd()
    {
        if (Environment.GetEnvironmentVariable("LIVE") != "1") return;
        var f = new LyricsFinder(zh: CloudLyrics.Core.ZhConverter.LoadEmbedded(), log: s => o.WriteLine(s));
        foreach (var (t, a, d) in new[] { ("周杰倫 Jay Chou【晴天】Official MV", "周杰倫 Jay Chou", 269_000L), ("Shape of You", "Ed Sheeran", 233_000L) })
        {
            var l = f.Find(t, a, d);
            o.WriteLine($"== {t}：來源={l?.Source} 同步={l?.Synced} 翻譯={l?.TranslationSource} 行數={l?.Lines.Count}");
        }
    }
}
