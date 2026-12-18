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

    data class Status(
        val state: Int = IDLE,
        val progress: Float = -1f,
        val text: String = ""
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
