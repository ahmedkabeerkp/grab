# Grab

Minimal personal Android app: paste a link, pick 360p / 720p / audio, download.
Powered by yt-dlp + ffmpeg + aria2c running **on your phone**. No server, no account, no ads.

## Get the APK (free, from your phone)

1. Create a **private** GitHub repo and put this whole folder in it (branch `main`).
2. GitHub builds it automatically (Actions tab, about 5 to 8 minutes).
3. Open the repo's **Releases** page on your phone, tap `Grab.apk`, install.
   Allow "Install unknown apps" for your browser when asked.
4. HyperOS: Settings > Apps > Grab > Battery saver > **No restrictions**, and lock the app in Recents.

Each build is signed with a fresh key, so uninstall the old Grab before installing a newer build.

## Use

- Paste a link (or use Share > Grab from any browser), choose quality, tap Download.
- Files land in `Downloads/Grab`.
- If a site stops working, tap **Update engine** (the app also does this once automatically after a failure).

## Privacy and security

- Permissions: internet, notifications, foreground service, wake lock. Nothing else (no storage, contacts, location, mic, camera).
- No analytics, no crash reporting, no ads, no accounts, no backups (`allowBackup=false`).
- Only plain `http(s)` links are accepted, so a pasted `file://` path or command flag can never reach yt-dlp.
- Downloads go to private app storage first, are copied into `Downloads/Grab`, then the private copy is deleted.
- Notifications are hidden on the lock screen and never show the link.
- The only servers contacted are the site you download from and, when the engine updates, github.com (yt-dlp releases).

## Limits

- Works with public videos on 1000+ sites. No DRM (Netflix, Prime, etc.), no login-only content.
- YouTube changes often; the engine update usually fixes breakage.
- Only download content you have the right to download.

## v1.1 changes

- Quality: 360p / 720p / 1080p / Audio only. Formats are chosen from yt-dlp's real format list (short side <= limit); there is no unrestricted fallback.
- After every download the file itself is inspected (ffprobe, falling back to MediaMetadataRetriever). The completion text shows the real resolution. A file above the limit is discarded, never saved.
- Unknown websites: if yt-dlp says "Unsupported URL", an "Open page and find video" button opens a locked-down WebView that lists HLS/DASH/MP4 sources the page loads. No JavaScript bridge.
- DRM (Widevine/PlayReady/FairPlay, encrypted DASH/HLS) is detected and reported. Grab never tries to bypass it.

## v1.2 changes

- Downloads now go to a private library inside Grab (app storage: uses phone space, invisible to Gallery/Files, removed on uninstall). Library screen with thumbnails; per-item "Save to Downloads" (optional copy) and "Delete".
- Built-in player: play/pause, seek bar, +/-10 s (buttons or double-tap), mute, delete, landscape fullscreen.
- Day/night theme toggle (first run follows the system), single header.
- Cloudflare browser check: Grab opens the page in its WebView, then hands the browser session (cookies + user agent) to yt-dlp. Browser impersonation (curl_cffi) is enabled automatically only if the engine contains it; the bundled engine does not.
- New adaptive app icon (with themed-icon layer).
