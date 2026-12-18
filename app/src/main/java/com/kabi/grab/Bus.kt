package com.kabi.grab

import android.os.Handler
import android.os.Looper

/** Tiny in-process channel between the download service and the screen. Nothing is persisted. */
object Bus {
    const val IDLE = 0
    const val RUNNING = 1
    const val DONE = 2
    const val ERROR = 3
    const val UPDATING = 4
    const val NEEDS_WEBVIEW = 5 // yt-dlp does not know this page; offer the WebView finder

    data class Status(
        val state: Int = IDLE,
        val progress: Float = -1f,
        val text: String = "",
        val pageUrl: String? = null,
        val mode: Int = 720,
        val path: String? = null // finished file (library), for the "Play now" button
    )

    @Volatile
    var last: Status = Status()
        private set

    @Volatile
    var listener: ((Status) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())

    fun post(s: Status) {
        last = s
        main.post { listener?.invoke(s) }
    }
}
