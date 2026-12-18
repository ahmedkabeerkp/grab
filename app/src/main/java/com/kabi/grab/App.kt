package com.kabi.grab

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Extracts yt-dlp / ffmpeg / aria2c on first run. Done off the main thread.
        Engine.warmUp(this)
    }
}
