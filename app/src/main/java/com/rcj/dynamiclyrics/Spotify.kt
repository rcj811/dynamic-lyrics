package com.rcj.dynamiclyrics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.rcj.dynamiclyrics.lyrics.Http
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Spotify Web API（PKCE 登入，不需要 Client Secret）：
 * 搜尋歌曲、在手機上的 Spotify 播放（需 Premium）、加入佇列。
 */
object Spotify {
    const val REDIRECT = "dynamiclyrics://spotify-callback"
    const val PKG = "com.spotify.music"
    private const val SCOPES = "user-read-playback-state user-modify-playback-state user-read-currently-playing"

    class ApiException(val code: Int, message: String) : IOException(message)

    data class SpTrack(val uri: String, val id: String, val title: String, val artist: String, val album: String, val durationMs: Long, val image: String?)

    val clientId get() = Prefs.str("sp_client")
    val loggedIn get() = Prefs.str("sp_refresh").isNotEmpty()

    // ---------------- 登入 ----------------

    fun loginIntent(): Intent {
        val verifier = randomString(64)
        Prefs.setStr("sp_verifier", verifier)
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )
        val url = "https://accounts.spotify.com/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", REDIRECT)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", challenge)
            .addQueryParameter("scope", SCOPES)
            .build().toString()
        return Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** 處理 dynamiclyrics://spotify-callback?code=…（背景執行緒呼叫）。 */
    fun handleCallback(uri: Uri): String? {
        uri.getQueryParameter("error")?.let { return "登入取消或失敗：$it" }
        val code = uri.getQueryParameter("code") ?: return "沒有收到授權碼"
        return try {
            token(
                mapOf(
                    "grant_type" to "authorization_code", "code" to code, "redirect_uri" to REDIRECT,
                    "client_id" to clientId, "code_verifier" to Prefs.str("sp_verifier"),
                )
            )
            null
        } catch (e: Exception) {
            "登入失敗：${e.message}"
        }
    }

    fun logout() {
        Prefs.setStr("sp_refresh", "")
        Prefs.setStr("sp_access", "")
        Prefs.setLong("sp_exp", 0)
    }

    private fun token(form: Map<String, String>) {
        val fb = FormBody.Builder()
        form.forEach { (k, v) -> fb.add(k, v) }
        val req = Request.Builder().url("https://accounts.spotify.com/api/token").post(fb.build()).build()
        Http.client.newCall(req).execute().use { r ->
            val body = r.body?.string() ?: ""
            if (!r.isSuccessful) {
                if (r.code == 400 && form["grant_type"] == "refresh_token") logout()
                throw ApiException(r.code, JSONObject(body.ifEmpty { "{}" }).optString("error_description", "HTTP ${r.code}"))
            }
            val j = JSONObject(body)
            Prefs.setStr("sp_access", j.getString("access_token"))
            Prefs.setLong("sp_exp", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000 - 60_000)
            j.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { Prefs.setStr("sp_refresh", it) }
        }
    }

    private fun accessToken(): String {
        if (!loggedIn) throw ApiException(401, "請先登入 Spotify")
        if (System.currentTimeMillis() >= Prefs.long("sp_exp") || Prefs.str("sp_access").isEmpty()) {
            token(mapOf("grant_type" to "refresh_token", "refresh_token" to Prefs.str("sp_refresh"), "client_id" to clientId))
        }
        return Prefs.str("sp_access")
    }

    private fun call(method: String, url: String, json: JSONObject? = null): String {
        val body = json?.toString()?.toRequestBody("application/json".toMediaType())
            ?: if (method == "GET") null else ByteArray(0).toRequestBody(null)
        val req = Request.Builder().url(url).method(method, body).header("Authorization", "Bearer ${accessToken()}").build()
        Http.client.newCall(req).execute().use { r ->
            val text = r.body?.string() ?: ""
            if (!r.isSuccessful) {
                val msg = try { JSONObject(text).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
                throw ApiException(r.code, when {
                    r.code == 403 && msg?.contains("premium", true) == true -> "需要 Spotify Premium 才能指定播放"
                    r.code == 404 -> "找不到可播放的裝置，請先打開 Spotify"
                    else -> msg ?: "HTTP ${r.code}"
                })
            }
            return text
        }
    }

    // ---------------- 搜尋 / 播放 ----------------

    fun search(q: String, offset: Int = 0): List<SpTrack> {
        val url = "https://api.spotify.com/v1/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", q).addQueryParameter("type", "track")
            .addQueryParameter("limit", "20").addQueryParameter("offset", offset.toString())
            .addQueryParameter("market", "from_token")
            .build().toString()
        return parseTracks(JSONObject(call("GET", url)).optJSONObject("tracks")?.optJSONArray("items") ?: JSONArray())
    }

    fun parseTracks(items: JSONArray): List<SpTrack> = (0 until items.length()).mapNotNull { i ->
        val t = items.optJSONObject(i) ?: return@mapNotNull null
        val artists = t.optJSONArray("artists") ?: JSONArray()
        val album = t.optJSONObject("album")
        val imgs = album?.optJSONArray("images")
        SpTrack(
            t.optString("uri"), t.optString("id"), t.optString("name"),
            (0 until artists.length()).joinToString(", ") { artists.getJSONObject(it).optString("name") },
            album?.optString("name") ?: "", t.optLong("duration_ms"),
            imgs?.optJSONObject(minOf(1, imgs.length() - 1).coerceAtLeast(0))?.optString("url"),
        )
    }

    private fun phoneDevice(): String? {
        val arr = JSONObject(call("GET", "https://api.spotify.com/v1/me/player/devices")).optJSONArray("devices") ?: return null
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }.filter { !it.optBoolean("is_restricted") }
        val d = list.firstOrNull { it.optString("type").equals("Smartphone", true) && it.optBoolean("is_active") }
            ?: list.firstOrNull { it.optString("type").equals("Smartphone", true) }
            ?: list.firstOrNull { it.optBoolean("is_active") }
        return d?.optString("id")
    }

    /**
     * 在手機的 Spotify 播放（背景執行緒）。
     * 如果 Spotify 沒開，先叫醒它再等裝置出現。
     */
    fun play(context: Context, tracks: List<SpTrack>, index: Int) {
        var device = try { phoneDevice() } catch (_: ApiException) { null }
        if (device == null) {
            wakeSpotify(context)
            for (i in 0 until 16) {
                Thread.sleep(700)
                device = try { phoneDevice() } catch (_: ApiException) { null }
                if (device != null) break
            }
        }
        val uris = JSONArray()
        tracks.drop(index).take(50).forEach { uris.put(it.uri) }
        val url = "https://api.spotify.com/v1/me/player/play" + (device?.let { "?device_id=$it" } ?: "")
        call("PUT", url, JSONObject().put("uris", uris))
    }

    fun queue(track: SpTrack) {
        call("POST", "https://api.spotify.com/v1/me/player/queue".toHttpUrl().newBuilder().addQueryParameter("uri", track.uri).build().toString())
    }

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(PKG, 0); true
    } catch (_: Exception) { false }

    private fun wakeSpotify(context: Context) {
        // Spotify 沒在執行時不會出現在裝置清單，先把它打開（播放後畫面會切回本 App）
        try {
            context.startActivity(
                (context.packageManager.getLaunchIntentForPackage(PKG) ?: return)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        } catch (_: Exception) {}
    }

    private fun randomString(n: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val r = SecureRandom()
        return (1..n).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }
}
