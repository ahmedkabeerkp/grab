package com.kabi.grab

import android.content.Context
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest

/** Initialises the bundled yt-dlp, ffmpeg and aria2c exactly once. Call from a background thread. */
object Engine {

    @Volatile
    private var ready = false

    @Volatile
    var hasAria = false
        private set

    @Volatile
    var initError: String? = null
        private set

    /**
     * True only if the bundled yt-dlp can impersonate a browser (needs the curl_cffi Python package).
     * The engine we ship does not include it, so this is normally false; it flips on by itself if a
     * future engine has it.
     */
    @Volatile
    var canImpersonate = false
        private set

    @Synchronized
    fun ensureReady(ctx: Context): Boolean {
        if (ready) return true
        return try {
            val app = ctx.applicationContext
            YoutubeDL.getInstance().init(app)
            FFmpeg.getInstance().init(app)
            hasAria = try {
                Aria2c.getInstance().init(app)
                true
            } catch (e: Throwable) {
                false
            }
            ready = true
            initError = null
            probeImpersonation()
            true
        } catch (e: Throwable) {
            initError = e.message ?: e.javaClass.simpleName
            false
        }
    }

    private fun probeImpersonation() {
        Thread {
            try {
                val r = YoutubeDL.getInstance().execute(
                    YoutubeDLRequest(emptyList<String>()).addOption("--list-impersonate-targets"),
                    "grab-probe", false, { _, _, _ -> }
                )
                // Each row ends with its source, e.g. "curl_cffi (unavailable)" when the package is missing.
                canImpersonate = r.out.lines().any {
                    it.contains("curl_cffi", ignoreCase = true) && !it.contains("unavailable", ignoreCase = true)
                }
            } catch (e: Throwable) {
                canImpersonate = false
            }
        }.start()
    }

    fun warmUp(ctx: Context) {
        Thread { ensureReady(ctx) }.start()
    }
}
