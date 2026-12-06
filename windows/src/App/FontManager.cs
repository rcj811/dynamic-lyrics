using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using System.Windows.Markup;
using System.Windows.Media;
using CloudLyrics.Core;
using Microsoft.Win32;

namespace CloudLyrics.App;

/// <summary>
/// 中文、英文字體分開設定。
/// - 芫荽：開源（SIL OFL），沒有就自動下載
/// - 標楷體：微軟授權字型，透過 Windows 官方「繁體中文補充字型」安裝
/// - Calibri：微軟授權字型，Windows 內建；萬一沒有就下載外觀相同的開源字型 Carlito（SIL OFL）
/// </summary>
public static class FontManager
{
    public const string Iansui = "芫荽";
    public const string Kai = "標楷體";
    public const string Calibri = "Calibri";
    const string KaiCapability = "Language.Fonts.Hant~~~und-HANT~0.0.1.0";

    /// <summary>可下載的開源字型。</summary>
    sealed record Download(string Family, string[] Files, string BaseUrl, string RegName);

    static readonly Download IansuiDl = new("Iansui", new[] { "Iansui-Regular.ttf" },
        "https://github.com/ButTaiwan/iansui/raw/main/fonts/ttf/", "芫荽 Regular (TrueType)");
    static readonly Download CarlitoDl = new("Carlito", new[] { "Carlito-Regular.ttf", "Carlito-Bold.ttf" },
        "https://github.com/google/fonts/raw/main/ofl/carlito/", "Carlito (TrueType)");

    static readonly XmlLanguage ZhTw = XmlLanguage.GetLanguage("zh-tw");
    static readonly string[] CjkLangs = { "zh-tw", "zh-hk", "zh-cn", "zh-sg", "ja-jp", "ko-kr" };

    public static string FontsDir => Paths.Ensure("fonts");
    static string FolderUri => new Uri(FontsDir.TrimEnd('\\') + "\\").AbsoluteUri;
    public static string KaiPath => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Fonts), "kaiu.ttf");

    static bool Downloaded(Download d) => d.Files.All(f => File.Exists(Path.Combine(FontsDir, f)) && new FileInfo(Path.Combine(FontsDir, f)).Length > 50_000);
    public static bool IansuiReady => Downloaded(IansuiDl);
    public static bool CarlitoReady => Downloaded(CarlitoDl);
    public static bool KaiReady => File.Exists(KaiPath) || SystemHas("DFKai-SB");
    public static bool CalibriInstalled => SystemHas("Calibri");

    static bool SystemHas(string name) =>
        Fonts.SystemFontFamilies.Any(f => f.Source.Equals(name, StringComparison.OrdinalIgnoreCase) || f.FamilyNames.Values.Any(v => v == name));

    public static string DisplayName(FontFamily f) => f.FamilyNames.TryGetValue(ZhTw, out var zh) ? zh : f.Source;
    static bool IsCjk(FontFamily f) => f.FamilyNames.Keys.Any(k => CjkLangs.Contains(k.IetfLanguageTag.ToLowerInvariant()));

    /// <summary>英文字體清單（所有字型＋Calibri）。</summary>
    public static List<string> EnglishChoices()
    {
        var list = Fonts.SystemFontFamilies.Where(f => !IsCjk(f)).Select(DisplayName).ToList();
        list.Add(Calibri);
        return list.Distinct().OrderBy(x => x == Calibri ? "0" : "1" + x).ToList();
    }

    /// <summary>中文字體清單（系統中文字型＋芫荽＋標楷體）。</summary>
    public static List<string> ChineseChoices()
    {
        var list = Fonts.SystemFontFamilies.Where(IsCjk).Select(DisplayName).ToList();
        list.Add(Iansui);
        list.Add(Kai);
        return list.Distinct().OrderBy(x => x == Iansui ? "0" : x == Kai ? "1" : "2" + x).ToList();
    }

    /// <summary>設定裡存的可能是英文原名（例：Microsoft JhengHei UI），換成清單上的顯示名稱。</summary>
    public static string DisplayOf(string name)
    {
        var f = Fonts.SystemFontFamilies.FirstOrDefault(x => x.Source == name);
        return f != null ? DisplayName(f) : name;
    }

    /// <summary>自我測試用：不管有沒有 Calibri 都下載 Carlito。</summary>
    public static Task<string?> DownloadCarlitoForTest() => DownloadAsync(CarlitoDl, null);

    /// <summary>這個字型還缺什麼？（null = 可以直接用）</summary>
    public static string? Missing(string name) => name switch
    {
        Iansui when !IansuiReady => "芫荽體尚未下載",
        Kai when !KaiReady => "這台電腦沒有標楷體",
        Calibri when !CalibriInstalled && !CarlitoReady => "這台電腦沒有 Calibri（可下載外觀相同的 Carlito）",
        _ => null,
    };

    /// <summary>把顯示名稱換成 WPF 字型來源。</summary>
    static string Spec(string name)
    {
        if (string.IsNullOrWhiteSpace(name)) return "";
        switch (name)
        {
            case Iansui: return IansuiReady ? FolderUri + "#Iansui" : "";
            case Kai: return File.Exists(KaiPath) ? new Uri(KaiPath).AbsoluteUri + "#DFKai-SB" : (SystemHas("DFKai-SB") ? "DFKai-SB" : "");
            case Calibri: return CalibriInstalled ? "Calibri" : (CarlitoReady ? FolderUri + "#Carlito" : "");
        }
        var f = Fonts.SystemFontFamilies.FirstOrDefault(x => DisplayName(x) == name || x.Source == name);
        return f?.Source ?? name;
    }

    /// <summary>組合字型：英文字母數字用英文字體，中文字落到中文字體（WPF 逐字挑第一個有這個字的字型）。</summary>
    public static FontFamily Build(string english, string chinese)
    {
        var parts = new[] { Spec(english), Spec(chinese), "Microsoft JhengHei UI", "Segoe UI" }.Where(x => x.Length > 0).Distinct();
        return new FontFamily(string.Join(", ", parts));
    }

    /// <summary>需要時下載 / 安裝。回傳 null 表示成功。</summary>
    public static Task<string?> EnsureAsync(string name, IProgress<int>? progress = null) => name switch
    {
        Iansui => DownloadAsync(IansuiDl, progress),
        Kai => InstallKaiAsync(),
        Calibri when !CalibriInstalled => DownloadAsync(CarlitoDl, progress),
        _ => Task.FromResult<string?>(null),
    };

    static async Task<string?> DownloadAsync(Download d, IProgress<int>? progress)
    {
        if (Downloaded(d)) return null;
        try
        {
            for (int i = 0; i < d.Files.Length; i++)
            {
                var dest = Path.Combine(FontsDir, d.Files[i]);
                if (File.Exists(dest) && new FileInfo(dest).Length > 50_000) continue;
                // 暫存檔要保留 .ttf 副檔名，Windows 字型檢查才認得；放在另一個資料夾以免被當成正式字型
                var part = Path.Combine(Paths.Ensure("fonts-tmp"), d.Files[i]);
                using (var req = new HttpRequestMessage(HttpMethod.Get, d.BaseUrl + d.Files[i]))
                {
                    req.Headers.TryAddWithoutValidation("User-Agent", "CloudLyrics-Windows");
                    using var resp = await Http.Client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead);
                    if (!resp.IsSuccessStatusCode) return $"下載失敗 HTTP {(int)resp.StatusCode}";
                    var total = resp.Content.Headers.ContentLength ?? 0;
                    await using var input = await resp.Content.ReadAsStreamAsync();
                    await using var output = File.Create(part);
                    var buf = new byte[1 << 16];
                    long done = 0; int n;
                    while ((n = await input.ReadAsync(buf)) > 0)
                    {
                        await output.WriteAsync(buf.AsMemory(0, n));
                        done += n;
                        if (total > 0) progress?.Report((int)((i * 100 + done * 100 / total) / d.Files.Length));
                    }
                }
                // 確認真的是這個字型
                var gt = new GlyphTypeface(new Uri(part));
                if (!gt.FamilyNames.Values.Any(v => v.Contains(d.Family, StringComparison.OrdinalIgnoreCase) || (d == IansuiDl && v.Contains(Iansui))))
                { File.Delete(part); return "下載的檔案不是正確的字型"; }
                File.Move(part, dest, true);
                InstallForUser(dest, d.Files.Length > 1 ? d.RegName.Replace("(TrueType)", Path.GetFileNameWithoutExtension(dest).Split('-').Last() + " (TrueType)") : d.RegName);
            }
            Log.I($"{d.Family} 字型下載完成");
            return null;
        }
        catch (Exception e) { return "下載失敗：" + e.Message; }
    }

    /// <summary>也安裝到「目前使用者」字型（不需系統管理員），Word 等程式也能用。</summary>
    static void InstallForUser(string file, string regName)
    {
        try
        {
            var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Microsoft", "Windows", "Fonts");
            Directory.CreateDirectory(dir);
            var dest = Path.Combine(dir, Path.GetFileName(file));
            if (!File.Exists(dest)) File.Copy(file, dest);
            using var key = Registry.CurrentUser.CreateSubKey(@"Software\Microsoft\Windows NT\CurrentVersion\Fonts");
            key?.SetValue(regName, dest);
            AddFontResource(dest);
            SendMessageTimeout(new IntPtr(0xffff), 0x001D, IntPtr.Zero, IntPtr.Zero, 2, 1000, out _); // WM_FONTCHANGE
        }
        catch (Exception e) { Log.I("安裝到系統字型失敗（不影響雲朵詞使用）：" + e.Message); }
    }

    /// <summary>用系統管理員權限安裝 Windows 官方「繁體中文補充字型」（內含標楷體）。</summary>
    static async Task<string?> InstallKaiAsync()
    {
        if (KaiReady) return null;
        try
        {
            var psi = new ProcessStartInfo("powershell.exe",
                $"-NoProfile -ExecutionPolicy Bypass -Command \"Add-WindowsCapability -Online -Name '{KaiCapability}'\"")
            { UseShellExecute = true, Verb = "runas", WindowStyle = ProcessWindowStyle.Hidden };
            using var p = Process.Start(psi);
            if (p == null) return "無法啟動安裝程式";
            await p.WaitForExitAsync();
            return KaiReady ? null : "安裝沒有完成（可到 Windows 設定 → 應用程式 → 選用功能 → 新增「繁體中文補充字型」）";
        }
        catch (System.ComponentModel.Win32Exception) { return "已取消（需要允許系統管理員權限）"; }
        catch (Exception e) { return "安裝失敗：" + e.Message; }
    }

    [DllImport("gdi32.dll", CharSet = CharSet.Unicode)] static extern int AddFontResource(string file);
    [DllImport("user32.dll")] static extern IntPtr SendMessageTimeout(IntPtr h, uint msg, IntPtr w, IntPtr l, uint flags, uint timeout, out IntPtr result);
}
