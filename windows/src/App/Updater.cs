using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Reflection;
using System.Text.Json.Nodes;
using System.Threading.Tasks;
using System.Windows.Threading;
using CloudLyrics.Core;

namespace CloudLyrics.App;

/// <summary>
/// 線上更新：開啟時與每 6 小時檢查 GitHub Releases（win-build-N），
/// 背景下載新版 exe，沒在播歌時自動換成新版並重新開啟。
/// </summary>
public static class Updater
{
    const string Repo = "rcj811/dynamic-lyrics";
    const string Asset = "CloudLyrics.exe";
    public static string Status { get; private set; } = "";
    public static event Action? StatusChanged;

    public sealed record Release(int Build, string Url, string Notes)
    {
        public string Version => $"v1.0.{Build}";
    }

    static Release? ready;
    static string? readyFile;
    static bool busy;
    static DateTime idleSince = DateTime.UtcNow;

    public static int CurrentBuild => Assembly.GetExecutingAssembly().GetName().Version?.Build ?? 0;
    public static string CurrentVersion => $"v1.0.{CurrentBuild}";

    static void SetStatus(string s) { Status = s; Log.I("更新：" + s); StatusChanged?.Invoke(); }

    public static void Start(Dispatcher ui)
    {
        CleanupOld();
        var check = new DispatcherTimer(TimeSpan.FromHours(6), DispatcherPriority.Background, (_, _) => { if (Settings.Current.AutoUpdate) CheckNow(); }, ui);
        check.Start();
        if (Settings.Current.AutoUpdate) ui.InvokeAsync(() => CheckNow());
        // 下載好之後，連續 20 秒沒在播歌就自動更新
        var idle = new DispatcherTimer(TimeSpan.FromSeconds(5), DispatcherPriority.Background, (_, _) =>
        {
            if (NowPlaying.State.Playing) idleSince = DateTime.UtcNow;
            if (ready != null && Settings.Current.AutoUpdate && (DateTime.UtcNow - idleSince).TotalSeconds >= 20) Apply();
        }, ui);
        idle.Start();
    }

    /// <summary>手動或自動檢查；手動且已下載好時直接更新。</summary>
    public static async void CheckNow(bool manual = false)
    {
        if (busy) return;
        if (ready != null) { if (manual) Apply(); return; }
        busy = true;
        try
        {
            SetStatus("檢查更新中…");
            var r = await Task.Run(CheckNewer);
            if (r == null) { SetStatus($"已是最新版 {CurrentVersion}"); return; }
            SetStatus($"發現新版 {r.Version}，下載中…");
            var file = await Task.Run(() => Download(r));
            ready = r; readyFile = file;
            SetStatus(NowPlaying.State.Playing ? $"{r.Version} 已下載，停止播歌後自動更新" : $"{r.Version} 已下載，即將更新");
            if (manual) Apply();
        }
        catch (Exception e) { SetStatus("更新失敗：" + e.Message); }
        finally { busy = false; }
    }

    public static Release? CheckNewer()
    {
        try { return CheckApi(); }
        catch (Exception e)
        {
            // GitHub API 有查詢次數限制；查不到就改讀發布清單 feed
            Log.I("GitHub API 失敗，改用 releases.atom：" + e.Message);
            return CheckAtom();
        }
    }

    static Release? CheckAtom()
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, $"https://github.com/{Repo}/releases.atom");
        req.Headers.TryAddWithoutValidation("User-Agent", "CloudLyrics-Windows");
        using var resp = Http.Client.Send(req);
        if (!resp.IsSuccessStatusCode) throw new IOException($"GitHub feed HTTP {(int)resp.StatusCode}");
        var xml = resp.Content.ReadAsStringAsync().GetAwaiter().GetResult();
        var best = System.Text.RegularExpressions.Regex.Matches(xml, @"/releases/tag/win-build-(\d+)")
            .Select(m => int.Parse(m.Groups[1].Value)).DefaultIfEmpty(0).Max();
        if (best <= CurrentBuild) return null;
        return new Release(best, $"https://github.com/{Repo}/releases/download/win-build-{best}/{Asset}", "");
    }

    static Release? CheckApi()
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, $"https://api.github.com/repos/{Repo}/releases?per_page=30");
        req.Headers.TryAddWithoutValidation("User-Agent", "CloudLyrics-Windows");
        req.Headers.TryAddWithoutValidation("Accept", "application/vnd.github+json");
        using var resp = Http.Client.Send(req);
        if (!resp.IsSuccessStatusCode) throw new IOException($"GitHub HTTP {(int)resp.StatusCode}");
        var arr = JsonNode.Parse(resp.Content.ReadAsStringAsync().GetAwaiter().GetResult()) as JsonArray;
        Release? best = null;
        foreach (var r in arr ?? new JsonArray())
        {
            var tag = (string?)r?["tag_name"] ?? "";
            if (!tag.StartsWith("win-build-") || !int.TryParse(tag["win-build-".Length..], out var b)) continue;
            if (b <= CurrentBuild || (best != null && b <= best.Build)) continue;
            var url = (r!["assets"] as JsonArray)?.FirstOrDefault(a => (string?)a?["name"] == Asset)?["browser_download_url"];
            if (url == null) continue;
            best = new Release(b, (string)url!, (string?)r["body"] ?? "");
        }
        return best;
    }

    static string Download(Release r)
    {
        var dir = Paths.Ensure("update");
        var target = Path.Combine(dir, $"CloudLyrics-{r.Build}.exe");
        if (File.Exists(target) && Verify(target, r)) return target;
        var part = target + ".part";
        using (var req = new HttpRequestMessage(HttpMethod.Get, r.Url))
        {
            req.Headers.TryAddWithoutValidation("User-Agent", "CloudLyrics-Windows");
            using var resp = Http.Client.Send(req, HttpCompletionOption.ResponseHeadersRead);
            if (!resp.IsSuccessStatusCode) throw new IOException($"下載 HTTP {(int)resp.StatusCode}");
            var total = resp.Content.Headers.ContentLength ?? 0;
            using var input = resp.Content.ReadAsStream();
            using var output = File.Create(part);
            var buf = new byte[1 << 16];
            long done = 0; int lastPct = -1, n;
            while ((n = input.Read(buf, 0, buf.Length)) > 0)
            {
                output.Write(buf, 0, n);
                done += n;
                if (total > 0) { var pct = (int)(done * 100 / total); if (pct != lastPct && pct % 5 == 0) { lastPct = pct; Status = $"下載 {r.Version} 中 {pct}%"; StatusChanged?.Invoke(); } }
            }
        }
        if (!Verify(part, r)) { File.Delete(part); throw new IOException("下載的檔案不完整或版本不符"); }
        File.Move(part, target, true);
        return target;
    }

    static bool Verify(string file, Release r)
    {
        try { var v = FileVersionInfo.GetVersionInfo(file); return v.FileBuildPart == r.Build && (v.ProductName ?? "").Contains("雲朵詞"); }
        catch { return false; }
    }

    /// <summary>把正在執行的 exe 換成新版並重新開啟（執行中的 exe 可以改名，但不能覆蓋）。</summary>
    public static void Apply()
    {
        if (ready == null || readyFile == null) return;
        var exe = Environment.ProcessPath;
        if (exe == null) return;
        var old = exe + ".old";
        try
        {
            if (File.Exists(old)) File.Delete(old);
            File.Move(exe, old);
            try { File.Copy(readyFile, exe, true); }
            catch { File.Move(old, exe); throw; }
        }
        catch (UnauthorizedAccessException)
        {
            ready = null;
            SetStatus("無法更新：雲朵詞所在的資料夾不能寫入，請把 CloudLyrics.exe 放到桌面、文件等自己的資料夾");
            return;
        }
        catch (Exception e)
        {
            ready = null;
            SetStatus("更新失敗：" + e.Message);
            return;
        }
        Log.I($"已換成 {ready.Version}，重新開啟");
        var args = CloudApp.MainVisible ? "--updated" : "--updated --tray";
        Process.Start(new ProcessStartInfo(exe, args) { UseShellExecute = false });
        CloudApp.Quit();
    }

    static void CleanupOld()
    {
        try
        {
            var exe = Environment.ProcessPath;
            if (exe != null && File.Exists(exe + ".old")) File.Delete(exe + ".old");
            foreach (var f in Directory.GetFiles(Paths.Ensure("update")))
            {
                var name = Path.GetFileNameWithoutExtension(f).Replace("CloudLyrics-", "").Replace(".exe", "");
                if (!int.TryParse(name, out var b) || b <= CurrentBuild) File.Delete(f);
            }
        }
        catch { }
    }
}
