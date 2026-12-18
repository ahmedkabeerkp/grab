package com.kabi.grab

import android.content.Context
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL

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
            true
        } catch (e: Throwable) {
            initError = e.message ?: e.javaClass.simpleName
            false
        }
    }

    fun warmUp(ctx: Context) {
        Thread { ensureReady(ctx) }.start()
    }
}
