package com.kabi.grab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import android.os.PowerManager
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File

/**
 * Runs one download at a time as a foreground service so HyperOS/Android does not kill it
 * when the screen turns off. Files are downloaded into private app storage, then copied into
 * Downloads/Grab through MediaStore (no storage permission needed), then the private copy is deleted.
 */
class DownloadService : Service() {

    companion object {
        const val ACTION_START = "com.kabi.grab.START"
        const val ACTION_CANCEL = "com.kabi.grab.CANCEL"
        const val EXTRA_URL = "url"
        const val EXTRA_MODE = "mode" // 360, 720, 1080, or 0 = audio only
        const val EXTRA_REFERER = "referer" // set when the URL came from the WebView finder
        const val EXTRA_UA = "ua"
        const val EXTRA_COOKIES = "cookies"

        fun start(ctx: android.content.Context, url: String, mode: Int, session: Session? = null) {
            val i = Intent(ctx, DownloadService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_MODE, mode)
            if (session != null) {
                session.referer?.let { i.putExtra(EXTRA_REFERER, it) }
                session.ua?.let { i.putExtra(EXTRA_UA, it) }
                session.cookies?.let { i.putExtra(EXTRA_COOKIES, it) }
            }
            ctx.startForegroundService(i)
        }

        private const val CHANNEL = "downloads"
        private const val NOTIF_PROGRESS = 1
        private const val NOTIF_FINAL = 2
        private const val PROC_ID = "grab-job"

        @Volatile
        private var running = false
    }

    @Volatile
    private var cancelled = false
    private var lastPct = -2
    private var lastText = ""

    private val nm: NotificationManager
        get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val ch = NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW)
        ch.lockscreenVisibility = Notification.VISIBILITY_SECRET
        nm.createNotificationChannel(ch)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                if (running) {
                    cancelled = true
                    try {
                        YoutubeDL.getInstance().destroyProcessById(PROC_ID)
                    } catch (e: Throwable) {
                        // ignore
                    }
                } else {
                    stopSelf()
                }
            }

            ACTION_START -> {
                // Must always be called promptly after startForegroundService().
                startForeground(
                    NOTIF_PROGRESS,
                    progressNotification("Starting…", -1),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
                val url = intent.getStringExtra(EXTRA_URL)
                val mode = intent.getIntExtra(EXTRA_MODE, 720)
                val referer = intent.getStringExtra(EXTRA_REFERER)
                val ua = intent.getStringExtra(EXTRA_UA)
                val cookies = intent.getStringExtra(EXTRA_COOKIES)
                val session = if (referer != null || ua != null || cookies != null) Session(referer, ua, cookies) else null
                if (running || url == null) {
                    if (!running) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                } else {
                    running = true
                    cancelled = false
                    Thread { runJob(url, mode, session) }.start()
                }
            }

            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- job

    private fun runJob(url: String, mode: Int, session: Session?) {
        val dir = File(filesDir, "job-" + System.currentTimeMillis())
        val pm = getSystemService(PowerManager::class.java)
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "grab:download")
        try {
            wl.acquire(2 * 60 * 60 * 1000L)
            report("Starting engine…", -1)
            if (!Engine.ensureReady(this)) {
                finish(Bus.ERROR, "Engine failed to start: ${Engine.initError}", "Download failed")
                return
            }
            dir.mkdirs()

            // 1) Ask yt-dlp what the page offers. If it does not know the site, offer the WebView finder.
            report("Reading video info…", -1)
            var info = fetchInfo(url, session)
            if (info.err != null && !cancelled && !info.unsupported && !info.drm && !info.blocked) {
                report("Updating engine, then retrying…", -1)
                try {
                    YoutubeDL.getInstance().updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
                } catch (e: Throwable) {
                    // keep going with the engine we have
                }
                info = fetchInfo(url, session)
            }
            if (cancelled) {
                finish(Bus.IDLE, "Cancelled", null)
                return
            }
            if (info.err != null) {
                when {
                    info.drm -> finish(Bus.ERROR, FormatPicker.DRM_MESSAGE, "Protected video")
                    (info.blocked || info.unsupported) && session == null -> offerWebView(url, mode, info.blocked)
                    info.blocked -> finish(
                        Bus.ERROR,
                        "The site's bot check still blocks Grab's downloader, even with your browser session.\n" +
                            "Grab can't get past it. (${info.err})",
                        "Download failed"
                    )
                    info.unsupported -> finish(
                        Bus.ERROR,
                        "Grab still can't find a downloadable video on that page.\n" +
                            "Press play in the finder and pick a video it lists instead. (${info.err})",
                        "Download failed"
                    )
                    else -> finish(Bus.ERROR, friendly(info.raw, info.err), "Download failed")
                }
                return
            }

            // 2) Choose the exact formats ourselves so the quality cap is enforced at selection time.
            val fmts = info.json?.let { InfoParser.parse(it) }
            val pick: Pick = when {
                fmts != null -> FormatPicker.pick(fmts, mode)
                mode == 0 -> Pick.Ok("ba[ext=m4a]/ba/b", null, null)
                else -> Pick.Ok(FormatPicker.legacySelector(mode), null, mode, "Used generic format filter.")
            }
            if (pick is Pick.Fail) {
                finish(Bus.ERROR, pick.message, if (pick.kind == Pick.Kind.DRM) "Protected video" else "Download failed")
                return
            }
            pick as Pick.Ok

            // 3) fast mode (aria2c, 16 connections)  2) normal mode
            var err: String? = attempt(url, mode, pick.selector, dir, Engine.hasAria, session)
            if (err != null && !cancelled) {
                clear(dir)
                err = attempt(url, mode, pick.selector, dir, false, session)
            }

            if (cancelled) {
                finish(Bus.IDLE, "Cancelled", null)
                return
            }
            if (err != null) {
                finish(Bus.ERROR, friendly(err, err), "Download failed")
                return
            }

            // 4) Look inside the finished file. We never report what was *selected*, only what is there.
            val file = pickOutput(dir)
            if (file == null) {
                finish(Bus.ERROR, "Download finished but no file was found.", "Download failed")
                return
            }
            report("Checking the file…", -1)
            val mi = Probe.inspect(this, file)
            val problem = verify(mi, mode)
            if (problem != null) {
                finish(Bus.ERROR, problem, "Download failed")
                return
            }

            report("Adding to your library…", -1)
            val saved = Library.adopt(this, file)
            if (saved == null) {
                finish(Bus.ERROR, "Download finished but the file couldn't be stored.", "Download failed")
            } else {
                finish(
                    Bus.DONE,
                    "Added to your Grab library:\n${saved.nameWithoutExtension}\n" +
                        "${describe(mi, mode)}${pick.note?.let { "\n$it" } ?: ""}",
                    "Added to library" + (if (mi != null && mi.hasVideo) " (${mi.size})" else ""),
                    saved.absolutePath
                )
            }
        } catch (t: Throwable) {
            finish(Bus.ERROR, t.message ?: "Unexpected error", "Download failed")
        } finally {
            try {
                if (wl.isHeld) wl.release()
            } catch (e: Throwable) {
                // ignore
            }
            dir.deleteRecursively()
            session?.cookies?.let { c -> File(c).takeIf { it.parentFile == cacheDir }?.delete() }
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    // ---------------------------------------------------------------- info + verification

    private class Fetch(
        val json: String?,
        val err: String?,
        val raw: String = "",
        val unsupported: Boolean = false,
        val drm: Boolean = false,
        val blocked: Boolean = false
    )

    private val noProgress: (Float, Long, String) -> Unit = { _, _, _ -> }

    private fun fetchInfo(url: String, session: Session?): Fetch {
        val req = YoutubeDLRequest(url)
        req.addOption("-J")
        req.addOption("--no-playlist")
        req.addOption("--playlist-items", "1")
        req.addOption("--no-warnings")
        req.addOption("--socket-timeout", 20)
        req.addOption("--retries", 3)
        applySession(req, session)
        return try {
            val r = YoutubeDL.getInstance().execute(req, PROC_ID, false, noProgress)
            Fetch(r.out, null)
        } catch (e: YoutubeDL.CanceledException) {
            Fetch(null, "Cancelled", "Cancelled")
        } catch (e: Throwable) {
            val raw = e.message ?: ""
            Fetch(
                null, errorLine(raw), raw,
                unsupported = raw.contains("Unsupported URL", ignoreCase = true),
                drm = raw.contains("DRM", ignoreCase = false),
                blocked = raw.contains("Cloudflare", ignoreCase = true) || raw.contains("anti-bot", ignoreCase = true)
            )
        }
    }

    /** Shares the WebView's browser session with yt-dlp, and turns on impersonation when the engine has it. */
    private fun applySession(req: YoutubeDLRequest, s: Session?) {
        if (s?.referer != null) req.addOption("--referer", s.referer)
        if (s?.ua != null) req.addOption("--user-agent", s.ua)
        if (s?.cookies != null) req.addOption("--cookies", s.cookies)
        if (Engine.canImpersonate) req.addOption("--extractor-args", "generic:impersonate")
    }

    private fun offerWebView(url: String, mode: Int, blocked: Boolean) {
        val text = if (blocked) {
            "This site shows a Cloudflare browser check, which Grab's downloader can't pass on its own.\n" +
                "Tap the button, let the page load (finish the check if asked), then pick the video. " +
                "Grab reuses that browser session."
        } else {
            "Grab's engine doesn't recognise this website.\n" +
                "It may still have a video you can download. Tap the button to open the page, " +
                "press play, and pick the video Grab finds."
        }
        Bus.post(Bus.Status(Bus.NEEDS_WEBVIEW, -1f, text, pageUrl = url, mode = mode))
    }

    /** Returns a problem description, or null if the file is acceptable. */
    private fun verify(mi: MediaInfo?, mode: Int): String? {
        if (mi == null) return null // could not inspect: reported as "not verified" in the summary
        if (mode == 0) {
            if (mi.hasVideo) return "Audio-only download unexpectedly contains a video stream, so it was discarded."
            if (!mi.hasAudio) return "The downloaded file has no audio stream."
            return null
        }
        if (!mi.hasVideo) return "The downloaded file has no video stream."
        if (mi.res in 1..Int.MAX_VALUE && mi.res > mode) {
            return "The source delivered ${mi.size}, which is above the ${mode}p limit you chose, " +
                "so it was discarded. Pick a higher quality for this video."
        }
        return null
    }

    private fun describe(mi: MediaInfo?, mode: Int): String {
        if (mi == null) return "Resolution: could not be verified."
        if (mode == 0) return "Audio only (checked with ${mi.via}: audio stream, no video stream)"
        val limit = if (mi.res in 1 until mode) " (best available at or below ${mode}p)" else ""
        val audio = if (mi.hasAudio) "with audio" else "NO audio track"
        return "Actual resolution: ${mi.size}, $audio$limit\nChecked with ${mi.via}"
    }

    /** Returns null on success, or a short error message. */
    private fun attempt(url: String, mode: Int, selector: String, dir: File, turbo: Boolean, session: Session?): String? {
        val req = YoutubeDLRequest(url)
        req.addOption("--no-playlist")
        req.addOption("--playlist-items", "1") // never pull a whole playlist by accident
        req.addOption("--no-mtime")
        req.addOption("--newline")
        req.addOption("--windows-filenames")
        req.addOption("--retries", 5)
        req.addOption("--fragment-retries", 5)
        req.addOption("--socket-timeout", 20)
        req.addOption("-N", 8) // parallel fragments for HLS/DASH
        // 70 characters keeps even non-Latin titles under the 255-byte filename limit.
        req.addOption("-o", dir.absolutePath + "/%(title).70s.%(ext)s")
        applySession(req, session)

        // The selector names exact format ids (or a capped filter). There is no unrestricted fallback.
        req.addOption("-f", selector)
        if (mode > 0) {
            req.addOption("--merge-output-format", "mp4")
        } else {
            req.addOption("-x")
            req.addOption("--audio-format", "m4a")
        }
        if (turbo) req.addOption("--downloader", "libaria2c.so")

        return try {
            val cb: (Float, Long, String) -> Unit = { p, _, _ ->
                if (p >= 0f) {
                    val pct = p.toInt().coerceIn(0, 100)
                    report("Downloading… $pct%", pct)
                }
            }
            YoutubeDL.getInstance().execute(req, PROC_ID, false, cb)
            null
        } catch (e: YoutubeDL.CanceledException) {
            "Cancelled"
        } catch (e: Throwable) {
            e.message ?: "Download failed"
        }
    }

    private fun errorLine(msg: String?): String {
        val lines = msg?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        val line = lines.lastOrNull { it.contains("ERROR", ignoreCase = true) }
            ?: lines.lastOrNull()
            ?: "Download failed"
        return line.take(300)
    }

    /** Turns yt-dlp's raw text into something readable, without hiding the real reason. */
    private fun friendly(raw: String, shortErr: String): String {
        val line = errorLine(raw.ifEmpty { shortErr })
        val l = raw.lowercase()
        return when {
            raw.contains("DRM") -> FormatPicker.DRM_MESSAGE
            "unsupported url" in l -> "Grab doesn't recognise this link.\n($line)"
            "requested format is not available" in l ->
                "That quality isn't available for this video. Try another quality.\n($line)"
            "sign in" in l || "log in" in l || "login" in l || "private video" in l || "members-only" in l ->
                "This video needs a login or is private. Grab can't download it.\n($line)"
            "http error 403" in l || "http error 429" in l ->
                "The site refused the download. It may block apps or need a login.\n($line)"
            else -> line
        }
    }

    private fun clear(dir: File) {
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }

    // ---------------------------------------------------------------- saving

    private fun pickOutput(dir: File): File? {
        val skip = listOf(".part", ".ytdl", ".aria2", ".temp", ".tmp")
        return dir.listFiles()
            ?.filter { f -> f.isFile && skip.none { f.name.endsWith(it) } && !f.name.contains(".part-") }
            ?.maxByOrNull { it.length() }
    }

    // ---------------------------------------------------------------- UI / notifications

    private fun report(text: String, pct: Int) {
        Bus.post(Bus.Status(Bus.RUNNING, if (pct >= 0) pct.toFloat() else -1f, text))
        if (pct != lastPct || text != lastText) {
            lastPct = pct
            lastText = text
            nm.notify(NOTIF_PROGRESS, progressNotification(text, pct))
        }
    }

    private fun finish(state: Int, screenText: String, notifText: String?, path: String? = null) {
        Bus.post(Bus.Status(state, if (state == Bus.DONE) 100f else -1f, screenText, path = path))
        if (notifText != null) {
            val open = PendingIntent.getActivity(
                this, 0,
                Intent(this, if (state == Bus.DONE) LibraryActivity::class.java else MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )
            val n = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Grab")
                .setContentText(notifText)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setContentIntent(open)
                .build()
            nm.notify(NOTIF_FINAL, n)
        }
    }

    private fun progressNotification(text: String, pct: Int): Notification {
        val cancel = PendingIntent.getService(
            this, 0,
            Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Grab")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null as Icon?, "Cancel", cancel).build())
        if (pct >= 0) b.setProgress(100, pct, false) else b.setProgress(0, 0, true)
        return b.build()
    }
}

/** Browser session handed over from the WebView finder: referer, user agent and a short-lived cookie file. */
class Session(val referer: String?, val ua: String?, val cookies: String?)
