package com.kabi.grab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import android.webkit.MimeTypeMap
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
        const val EXTRA_MODE = "mode" // 360, 720, or 0 = audio only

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
                if (running || url == null) {
                    if (!running) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                } else {
                    running = true
                    cancelled = false
                    Thread { runJob(url, mode) }.start()
                }
            }

            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- job

    private fun runJob(url: String, mode: Int) {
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

            // 1) fast mode (aria2c, 16 connections)  2) normal mode  3) update yt-dlp, then normal mode
            var err: String? = attempt(url, mode, dir, Engine.hasAria)
            if (err != null && !cancelled) {
                clear(dir)
                err = attempt(url, mode, dir, false)
            }
            if (err != null && !cancelled) {
                report("Updating engine, then retrying…", -1)
                try {
                    YoutubeDL.getInstance().updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
                } catch (e: Throwable) {
                    // keep going with the engine we have
                }
                clear(dir)
                err = attempt(url, mode, dir, false)
            }

            if (cancelled) {
                finish(Bus.IDLE, "Cancelled", null)
                return
            }
            if (err != null) {
                finish(Bus.ERROR, err, "Download failed")
                return
            }

            report("Saving to Downloads…", -1)
            val saved = saveToDownloads(dir)
            if (saved == null) {
                finish(Bus.ERROR, "Download finished but no file was found.", "Download failed")
            } else {
                finish(Bus.DONE, "Saved: $saved\nFolder: Downloads/Grab", "Saved to Downloads/Grab")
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
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** Returns null on success, or a short error message. */
    private fun attempt(url: String, mode: Int, dir: File, turbo: Boolean): String? {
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

        when (mode) {
            360 -> {
                req.addOption("-f", videoFormat(360))
                req.addOption("--merge-output-format", "mp4")
            }

            720 -> {
                req.addOption("-f", videoFormat(720))
                req.addOption("--merge-output-format", "mp4")
            }

            else -> {
                req.addOption("-f", "ba[ext=m4a]/ba/b")
                req.addOption("-x")
                req.addOption("--audio-format", "m4a")
            }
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
            errorLine(e.message)
        }
    }

    /** Prefers mp4/m4a (plays everywhere); "<=?" also accepts sites that do not report a height. */
    private fun videoFormat(h: Int): String =
        "bv*[height<=?$h][ext=mp4]+ba[ext=m4a]/b[height<=?$h][ext=mp4]/bv*[height<=?$h]+ba/b[height<=?$h]/b"

    private fun errorLine(msg: String?): String {
        val lines = msg?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        val line = lines.lastOrNull { it.contains("ERROR", ignoreCase = true) }
            ?: lines.lastOrNull()
            ?: "Download failed"
        return line.take(300)
    }

    private fun clear(dir: File) {
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }

    // ---------------------------------------------------------------- saving

    private fun saveToDownloads(dir: File): String? {
        val skip = listOf(".part", ".ytdl", ".aria2", ".temp", ".tmp")
        val file = dir.listFiles()
            ?.filter { f -> f.isFile && skip.none { f.name.endsWith(it) } && !f.name.contains(".part-") }
            ?.maxByOrNull { it.length() }
            ?: return null

        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
            ?: "application/octet-stream"
        val values = ContentValues()
        values.put(MediaStore.Downloads.DISPLAY_NAME, file.name)
        values.put(MediaStore.Downloads.MIME_TYPE, mime)
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Grab")
        values.put(MediaStore.Downloads.IS_PENDING, 1)

        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("Cannot open Downloads")
            out.use { o -> file.inputStream().use { i -> i.copyTo(o, 1 shl 20) } }
            val done = ContentValues()
            done.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, done, null, null)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
        return file.name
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

    private fun finish(state: Int, screenText: String, notifText: String?) {
        Bus.post(Bus.Status(state, if (state == Bus.DONE) 100f else -1f, screenText))
        if (notifText != null) {
            val open = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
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
