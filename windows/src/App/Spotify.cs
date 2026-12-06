using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Threading;
using System.Threading.Tasks;
using CloudLyrics.Core;

namespace CloudLyrics.App;

/// <summary>Spotify Web API（PKCE 登入，不需要 Client Secret）：搜尋、在電腦上的 Spotify 播放、加入待播。</summary>
public static class Spotify
{
    public const int Port = 43821;
    public static string Redirect => $"http://127.0.0.1:{Port}/callback";
    const string Scopes = "user-read-playback-state user-modify-playback-state user-read-currently-playing";

    public sealed record SpTrack(string Uri, string Id, string Title, string Artist, string Album, long DurationMs, string? Image);

    static string access = "";
    static DateTime accessExp = DateTime.MinValue;

    public static bool LoggedIn => Settings.Current.SpotifyRefresh.Length > 0;

    // ---------------- 登入 ----------------

    /// <summary>開瀏覽器登入，等待 127.0.0.1 回傳授權碼。回傳 null 表示成功，否則為錯誤訊息。</summary>
    public static async Task<string?> LoginAsync(CancellationToken ct = default)
    {
        var clientId = Settings.Current.SpotifyClientId.Trim();
        if (clientId.Length < 20) return "請先填入 Client ID";
        var verifier = RandomString(64);
        var challenge = Base64Url(SHA256.HashData(Encoding.ASCII.GetBytes(verifier)));
        var url = "https://accounts.spotify.com/authorize?client_id=" + Uri.EscapeDataString(clientId) +
                  "&response_type=code&redirect_uri=" + Uri.EscapeDataString(Redirect) +
                  "&code_challenge_method=S256&code_challenge=" + challenge +
                  "&scope=" + Uri.EscapeDataString(Scopes);

        using var listener = new TcpListener(IPAddress.Loopback, Port);
        try { listener.Start(); } catch (Exception e) { return $"無法開啟本機連接埠 {Port}：{e.Message}"; }
        Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });

        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromMinutes(5));
        string? code;
        try
        {
            var query = await WaitCallbackAsync(listener, timeout.Token);
            if (query.TryGetValue("error", out var err)) return "登入取消或失敗：" + err;
            if (!query.TryGetValue("code", out code)) return "沒有收到授權碼";
        }
        catch (OperationCanceledException) { return "等待登入逾時"; }

        try
        {
            await TokenAsync(new Dictionary<string, string>
            {
                ["grant_type"] = "authorization_code", ["code"] = code, ["redirect_uri"] = Redirect,
                ["client_id"] = clientId, ["code_verifier"] = verifier,
            });
            return null;
        }
        catch (Exception e) { return "登入失敗：" + e.Message; }
    }

    /// <summary>接一個瀏覽器的回傳連線，解析網址參數，回一個「可以關閉此頁」的頁面。</summary>
    public static async Task<Dictionary<string, string>> WaitCallbackAsync(TcpListener listener, CancellationToken ct)
    {
        while (true)
        {
            using var client = await listener.AcceptTcpClientAsync(ct);
            using var stream = client.GetStream();
            var buf = new byte[8192];
            int n = await stream.ReadAsync(buf, ct);
            var req = Encoding.ASCII.GetString(buf, 0, n);
            var first = req.Split("\r\n")[0];             // GET /callback?code=xxx HTTP/1.1
            var parts = first.Split(' ');
            if (parts.Length < 2 || !parts[1].StartsWith("/callback")) { await Respond(stream, "404", "Not found"); continue; }
            var q = ParseQuery(parts[1]);
            var ok = q.ContainsKey("code");
            await Respond(stream, "200 OK", ok ? "雲朵詞已登入 Spotify，可以關閉這個頁面。" : "登入沒有完成，請回到雲朵詞重試。");
            return q;
        }
    }

    static async Task Respond(NetworkStream s, string status, string text)
    {
        var html = $"<!doctype html><meta charset=utf-8><title>雲朵詞</title><body style='font-family:sans-serif;padding:40px;font-size:20px'>{WebUtility.HtmlEncode(text)}</body>";
        var body = Encoding.UTF8.GetBytes(html);
        var head = Encoding.ASCII.GetBytes($"HTTP/1.1 {status}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {body.Length}\r\nConnection: close\r\n\r\n");
        await s.WriteAsync(head);
        await s.WriteAsync(body);
    }

    public static Dictionary<string, string> ParseQuery(string pathAndQuery)
    {
        var d = new Dictionary<string, string>();
        var i = pathAndQuery.IndexOf('?');
        if (i < 0) return d;
        foreach (var kv in pathAndQuery[(i + 1)..].Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var p = kv.Split('=', 2);
            d[Uri.UnescapeDataString(p[0])] = p.Length > 1 ? Uri.UnescapeDataString(p[1].Replace('+', ' ')) : "";
        }
        return d;
    }

    public static void Logout()
    {
        Settings.Update(s => s.SpotifyRefresh = "");
        access = "";
    }

    static async Task TokenAsync(Dictionary<string, string> form)
    {
        using var resp = await Http.Client.PostAsync("https://accounts.spotify.com/api/token", new FormUrlEncodedContent(form));
        var body = await resp.Content.ReadAsStringAsync();
        if (!resp.IsSuccessStatusCode)
        {
            if ((int)resp.StatusCode == 400 && form["grant_type"] == "refresh_token") Logout();
            string msg = $"HTTP {(int)resp.StatusCode}";
            try { msg = (string?)JsonNode.Parse(body)?["error_description"] ?? msg; } catch { }
            throw new IOException(msg);
        }
        var j = JsonNode.Parse(body)!;
        access = (string)j["access_token"]!;
        accessExp = DateTime.UtcNow.AddSeconds(((int?)j["expires_in"] ?? 3600) - 60);
        var refresh = (string?)j["refresh_token"];
        if (!string.IsNullOrEmpty(refresh)) Settings.Update(s => s.SpotifyRefresh = refresh!, notify: false);
    }

    static async Task<string> AccessTokenAsync()
    {
        if (!LoggedIn) throw new IOException("請先登入 Spotify");
        if (access.Length == 0 || DateTime.UtcNow >= accessExp)
            await TokenAsync(new Dictionary<string, string>
            {
                ["grant_type"] = "refresh_token", ["refresh_token"] = Settings.Current.SpotifyRefresh, ["client_id"] = Settings.Current.SpotifyClientId.Trim(),
            });
        return access;
    }

    static async Task<string> CallAsync(HttpMethod method, string url, JsonNode? json = null)
    {
        using var req = new HttpRequestMessage(method, url);
        req.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", await AccessTokenAsync());
        if (json != null) req.Content = new StringContent(json.ToJsonString(), Encoding.UTF8, "application/json");
        else if (method != HttpMethod.Get) req.Content = new ByteArrayContent(Array.Empty<byte>());
        using var resp = await Http.Client.SendAsync(req);
        var text = await resp.Content.ReadAsStringAsync();
        if (!resp.IsSuccessStatusCode)
        {
            string? msg = null;
            try { msg = (string?)JsonNode.Parse(text)?["error"]?["message"]; } catch { }
            throw new IOException((int)resp.StatusCode switch
            {
                403 when msg?.Contains("premium", StringComparison.OrdinalIgnoreCase) == true => "需要 Spotify Premium 才能指定播放",
                404 => "找不到可播放的裝置，請先打開 Spotify",
                _ => msg ?? $"HTTP {(int)resp.StatusCode}",
            });
        }
        return text;
    }

    public static async Task<List<SpTrack>> SearchAsync(string q, int offset = 0)
    {
        var url = $"https://api.spotify.com/v1/search?q={Uri.EscapeDataString(q)}&type=track&limit=30&offset={offset}&market=from_token";
        var items = JsonNode.Parse(await CallAsync(HttpMethod.Get, url))?["tracks"]?["items"] as JsonArray;
        return ParseTracks(items);
    }

    public static List<SpTrack> ParseTracks(JsonArray? items)
    {
        if (items == null) return new();
        return items.Where(t => t != null).Select(t =>
        {
            var artists = t!["artists"] as JsonArray;
            var album = t["album"];
            var imgs = album?["images"] as JsonArray;
            string? img = imgs is { Count: > 0 } ? (string?)imgs[Math.Min(1, imgs.Count - 1)]?["url"] : null;
            return new SpTrack((string?)t["uri"] ?? "", (string?)t["id"] ?? "", (string?)t["name"] ?? "",
                string.Join(", ", artists?.Select(a => (string?)a?["name"] ?? "") ?? Enumerable.Empty<string>()),
                (string?)album?["name"] ?? "", (long?)t["duration_ms"] ?? 0, img);
        }).ToList();
    }

    static async Task<string?> ComputerDeviceAsync()
    {
        var arr = JsonNode.Parse(await CallAsync(HttpMethod.Get, "https://api.spotify.com/v1/me/player/devices"))?["devices"] as JsonArray;
        var list = arr?.Where(d => d != null && (bool?)d["is_restricted"] != true).ToList() ?? new();
        var dev = list.FirstOrDefault(d => ((string?)d!["type"])?.Equals("Computer", StringComparison.OrdinalIgnoreCase) == true && (bool?)d["is_active"] == true)
                  ?? list.FirstOrDefault(d => ((string?)d!["type"])?.Equals("Computer", StringComparison.OrdinalIgnoreCase) == true)
                  ?? list.FirstOrDefault(d => (bool?)d!["is_active"] == true);
        return (string?)dev?["id"];
    }

    /// <summary>用電腦上的 Spotify 播放；沒開就先叫起來。</summary>
    public static async Task PlayAsync(IReadOnlyList<SpTrack> list, int index)
    {
        string? device = null;
        try { device = await ComputerDeviceAsync(); } catch { }
        if (device == null)
        {
            try { Process.Start(new ProcessStartInfo("spotify:") { UseShellExecute = true }); } catch { }
            for (int i = 0; i < 20 && device == null; i++)
            {
                await Task.Delay(700);
                try { device = await ComputerDeviceAsync(); } catch { }
            }
        }
        var uris = new JsonArray(list.Skip(index).Take(50).Select(t => (JsonNode)JsonValue.Create(t.Uri)!).ToArray());
        var url = "https://api.spotify.com/v1/me/player/play" + (device != null ? "?device_id=" + device : "");
        await CallAsync(HttpMethod.Put, url, new JsonObject { ["uris"] = uris });
    }

    public static Task QueueAsync(SpTrack t) =>
        CallAsync(HttpMethod.Post, "https://api.spotify.com/v1/me/player/queue?uri=" + Uri.EscapeDataString(t.Uri));

    static string RandomString(int n)
    {
        const string chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        var bytes = RandomNumberGenerator.GetBytes(n);
        return new string(bytes.Select(b => chars[b % chars.Length]).ToArray());
    }

    static string Base64Url(byte[] b) => Convert.ToBase64String(b).TrimEnd('=').Replace('+', '-').Replace('/', '_');
}
