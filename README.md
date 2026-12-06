# 雲朵詞（Android）

播歌時自動顯示同步歌詞與中文翻譯（類似 iPhone 的「靈動歌詞」App）。

## 功能
- **自動偵測播放中的歌**：Spotify、YouTube Music、KKBOX… 任何音樂 App（需開啟「通知存取」）
- **內建 YouTube 搜尋播放**：背景、關螢幕持續播放，全螢幕卡拉OK 掃色歌詞跟著唱
- **Spotify 搜尋播放**：登入後直接搜尋、用手機上的 Spotify 播放 / 加入待播（需 Premium）
- **網路找歌詞**：網易雲音樂、QQ 音樂、LRCLIB 同時搜尋，自動挑最符合的同步歌詞；可手動換歌詞、微調時間
- **中文翻譯**：外文歌先用網易雲 / QQ 的人工翻譯，沒有才用 Google 翻譯；簡體自動轉台灣正體
- **顯示位置**：全螢幕歌詞、懸浮窗（可拖曳、鎖定點穿）、鎖定畫面 / 通知列、桌面小工具、點亮螢幕直接顯示

## 下載
到 [Releases](../../releases/latest) 下載 `dynamic-lyrics.apk`。App 每次開啟會自動檢查新版。

## Spotify 設定
1. 到 https://developer.spotify.com/dashboard 建立 App
2. Redirect URI 填 `dynamiclyrics://spotify-callback`，勾選 Web API
3. 把 Client ID 貼到 App 的「設定 → Spotify」並登入

簡繁轉換字典取自 zhconv（GPLv2，MediaWiki / OpenCC 詞彙表）。
